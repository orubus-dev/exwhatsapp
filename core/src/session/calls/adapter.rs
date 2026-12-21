//! Adapt the library's host contract to the *current* account's existing
//! socket, authenticated device directory, and serialized Signal store.
use super::super::{build_prekey_lookup, group, parse_key_bundle, signal};
use super::*;
use crate::pipeline::{device_of, strip_device};
use direct::{CallAckFuture, DirectCallKeys};
use wacore::iq::{spec::IqSpec, tctoken};
use wacore::message_processing::EncType;
use wacore::messages::MessageUtils;
use wacore::stanza::call::OfferDeviceKey;
use wacore_binary::{NodeContent as Content, NodeValue};
use whatsapp_rust::voip::{
    transport::RelayMediaChannelFactory, RelayEndpointParams, RelayTransportFactory,
};
use whatsapp_rust::voip_control::wacore_backend::MediaBackendHost;
use whatsapp_rust::{Runtime, TokioRuntime};

pub(super) fn convert(n: &proto::Node) -> Node {
    let mut out = Node {
        tag: n.tag.clone().into(),
        ..Default::default()
    };
    for (k, v) in &n.attrs {
        let jid = v.contains('@').then(|| v.parse::<Jid>().ok()).flatten();
        out.attrs.insert(
            k.clone(),
            jid.map(NodeValue::from)
                .unwrap_or_else(|| v.as_str().into()),
        );
    }
    out.content = match &n.content {
        proto::NodeContent::None => None,
        proto::NodeContent::Str(s) => Some(Content::String(s.as_str().into())),
        proto::NodeContent::Bytes(b) => Some(Content::Bytes(b.clone())),
        proto::NodeContent::Children(c) => Some(Content::Nodes(c.iter().map(convert).collect())),
    };
    out
}

fn outbound(n: Node) -> proto::Node {
    proto::Node {
        tag: n.tag.into_owned(),
        attrs: n
            .attrs
            .iter()
            .map(|(k, v)| (k.to_string(), v.to_string()))
            .collect(),
        content: match n.content {
            None => proto::NodeContent::None,
            Some(Content::String(s)) => proto::NodeContent::Str(s.to_string()),
            Some(Content::Bytes(b)) => proto::NodeContent::Bytes(b),
            Some(Content::Nodes(c)) => {
                proto::NodeContent::Children(c.into_iter().map(outbound).collect())
            }
        },
    }
}

fn setup() -> CallError {
    CallError::Setup("Call session unavailable".into())
}
type Store = crate::store::Store;
impl Host {
    // A closure runs synchronously on the session loop, like a regular send.
    // No session can advance between load and commit, or cross a reconnect.
    async fn store<T: Send + 'static>(
        &self,
        f: impl FnOnce(&Store, &Creds) -> Result<T, CallError> + Send + 'static,
    ) -> Result<T, CallError> {
        let (tx, rx) = oneshot::channel();
        self.tx
            .send(Cmd::CallTask(Box::new(move |db, creds| {
                if !tx.is_closed() {
                    let _ = tx.send(f(db, creds));
                }
            })))
            .map_err(|_| setup())?;
        rx.await.map_err(|_| setup())?
    }

    async fn iq(&self, node: proto::Node) -> Result<proto::Node, CallError> {
        let (tx, rx) = oneshot::channel();
        self.tx
            .send(Cmd::SendNode {
                node,
                reply: Some(tx),
            })
            .map_err(|_| setup())?;
        tokio::time::timeout(Duration::from_secs(15), rx)
            .await
            .map_err(|_| setup())?
            .map_err(|_| setup())?
            .map_err(|_| setup())
    }

    async fn issue(&self, peer: &Jid) -> Result<(), CallError> {
        let peer = peer.to_non_ad();
        let k = format!("tc-sent:{peer}");
        let shared = self.shared.upgrade().ok_or_else(setup)?;
        let old = db_of(&shared)
            .load_pref(&k)
            .ok()
            .and_then(|t| t.parse().ok());
        if !tctoken::should_send_new_tc_token_with(old, &Default::default()) {
            return Ok(());
        }
        let query = tctoken::IssuePrivacyTokensSpec::new(std::slice::from_ref(&peer));
        let node = wacore::request::RequestUtils::build_iq_node_with_id(
            query.build_iq(),
            self.generate_request_id().into(),
        );
        let res = convert(&self.iq(outbound(node)).await?);
        let response = query
            .parse_response(&res.as_node_ref())
            .map_err(|_| setup())?;
        self.store(move |db, _| {
            for entry in response.tokens {
                if entry.jid.to_non_ad() == peer {
                    cache_token(db, &peer.to_string(), entry.timestamp, &entry.token)
                }
            }
            db.save_pref(&k, &query.timestamp.to_string())
                .map_err(|_| setup())
        })
        .await
    }
}

pub(crate) fn cache_token(db: &Store, peer: &str, time: i64, token: &[u8]) {
    if !group::valid_member(peer)
        || token.is_empty()
        || token.len() > 4096
        || time > crate::pipeline::now_millis() / 1000 + 60
        || time < tctoken::tc_token_expiration_cutoff()
    {
        return;
    }
    let key = format!("tc-call:{peer}");
    if db
        .load_pref(&key)
        .ok()
        .and_then(|s| s.split_once(':')?.0.parse::<i64>().ok())
        .is_some_and(|t| t > time)
    {
        return;
    }
    let _ = db.save_pref(&key, &format!("{}:{}", time, hex::encode(token)));
}
pub(crate) fn learn_token(shared: &Arc<Shared>, node: &proto::Node) {
    let Some(from) = node.attr("from") else {
        return;
    };
    let from = strip_device(from);
    if !group::valid_member(&from) {
        return;
    }
    let db = db_of(shared);
    let peer = if from.ends_with("@lid") {
        from
    } else {
        db.call_lid(&from).unwrap_or(from)
    };
    if let Ok(tokens) = tctoken::parse_privacy_token_notification(&convert(node).as_node_ref()) {
        for t in tokens {
            cache_token(&db, &peer, t.timestamp, &t.token)
        }
    }
}

struct DropAck(Arc<Mutex<Waiters>>, String);
impl Drop for DropAck {
    fn drop(&mut self) {
        self.0.lock().unwrap().remove(&self.1);
    }
}

#[async_trait::async_trait]
impl DirectCallHost for Host {
    fn call_state(&self) -> &DirectCallState {
        &self.state
    }
    fn runtime(&self) -> Arc<dyn Runtime> {
        Arc::new(TokioRuntime)
    }
    fn own_lid(&self) -> Option<Jid> {
        Some(self.lid.clone())
    }
    fn own_pn(&self) -> Option<Jid> {
        Some(self.pn.clone())
    }
    fn is_connected(&self) -> bool {
        self.live.load(Ordering::Acquire) && !self.tx.is_closed()
    }
    fn generate_request_id(&self) -> String {
        hex::encode_upper(crate::crypto::random_bytes(12))
    }
    async fn namespace_alias(&self, peer: &Jid) -> Option<Jid> {
        let shared = self.shared.upgrade()?;
        let db = db_of(&shared);
        let src = peer.to_non_ad_string();
        let alias = if src.ends_with("@lid") {
            db.load_pref(&format!("number:{src}")).ok()?
        } else {
            db.call_lid(&src)?
        };
        if !group::valid_member(&alias) {
            return None;
        }
        let mut mapped = alias.parse::<Jid>().ok()?;
        mapped.device = peer.device;
        Some(mapped)
    }
    async fn learn_identity(
        &self,
        lid: &Jid,
        pn: &Jid,
        cache_only: bool,
        has_username: bool,
    ) -> Result<(), CallError> {
        // Respect redacted caller identity and never overwrite an established
        // phone mapping based on a call alone.
        if cache_only || has_username {
            return Ok(());
        }
        let (lid, pn) = (lid.to_non_ad_string(), pn.to_non_ad_string());
        self.store(move |db, _| {
            if db.load_pref(&format!("number:{lid}")).is_err() {
                db.remember_number(&lid, &pn);
            }
            Ok(())
        })
        .await
    }
    async fn resolve_peer(&self, peer: &Jid) -> Result<Jid, CallError> {
        let id = peer.to_non_ad_string();
        if !group::valid_member(&id)
            || id == self.lid.to_non_ad_string()
            || id == self.pn.to_non_ad_string()
        {
            return Err(CallError::Media("invalid call recipient"));
        }
        if id.ends_with("@lid") {
            return Ok(peer.to_non_ad());
        }
        // Query the account directory for the exact phone number, rather
        // than trusting local phonebook aliases or stale recycled numbers.
        let res = self
            .iq(group::devices_request(std::slice::from_ref(&id)))
            .await?;
        let list = res
            .child("usync")
            .and_then(|n| n.child("list"))
            .ok_or_else(setup)?;
        let mut matches = list
            .children()
            .iter()
            .filter(|n| n.tag == "user" && n.attr("jid") == Some(&id));
        let lid = matches
            .next()
            .and_then(|n| n.child("lid"))
            .and_then(|n| n.attr("val"))
            .filter(|l| group::valid_member(l) && l.ends_with("@lid"))
            .ok_or(CallError::Media("missing linked identity"))?;
        if matches.next().is_some() || lid == self.lid.to_non_ad_string() {
            return Err(setup());
        }
        let target = lid.parse::<Jid>().map_err(|_| setup())?;
        self.learn_identity(&target, peer, false, false).await?;
        Ok(target)
    }

    async fn prepare_keys(
        &self,
        peer: &Jid,
        plaintext: &[u8],
    ) -> Result<DirectCallKeys, CallError> {
        let id = peer.to_non_ad_string();
        if !group::valid_member(&id) || !id.ends_with("@lid") || id == self.lid.to_non_ad_string() {
            return Err(setup());
        }
        let users = vec![id.clone()];
        let response = self.iq(group::devices_request(&users)).await?;
        let (devices, missing) = self
            .store(move |db, creds| {
                if !super::super::identity_ready(creds) {
                    return Err(CallError::MissingDeviceIdentity);
                }
                let devices = group::devices(&users, &response, creds).map_err(CallError::Setup)?;
                if !devices.contains(&users[0]) || devices.len() > 64 {
                    return Err(setup());
                }
                let missing = devices
                    .iter()
                    .filter(|d| !signal::has_session(db, &users[0], device_of(d)))
                    .cloned()
                    .collect::<Vec<_>>();
                Ok((devices, missing))
            })
            .await?;
        let mut bundles = HashMap::new();
        if !missing.is_empty() {
            let keys = self.iq(group::keys_request(&missing)).await?;
            for entry in keys
                .child("list")
                .ok_or_else(setup)?
                .children()
                .iter()
                .filter(|n| n.tag == "user")
            {
                let raw = entry.attr("jid").ok_or_else(setup)?;
                let normalized = group::device_id(raw, device_of(raw));
                if !missing.contains(&normalized) {
                    continue;
                }
                let bundle = parse_key_bundle(entry).ok_or_else(setup)?;
                if !group::valid_bundle(&bundle) {
                    return Err(setup());
                }
                if bundles.insert(normalized, bundle).is_some() {
                    return Err(setup());
                }
            }
        }
        // The library supplies a padded V2 message. EXWA's regular direct
        // messaging layer already performs that framing exactly once.
        let body = MessageUtils::unpad_message_ref(plaintext, 2)
            .map_err(|_| setup())?
            .to_vec();
        let packet = self
            .store(move |db, creds| {
                group::Plan::call_envelope(db, creds, id, devices, bundles, body)
                    .map_err(CallError::Setup)
            })
            .await?;
        let mut keys = Vec::new();
        for to in packet.child("participants").ok_or_else(setup)?.children() {
            let enc = to.child("enc").ok_or_else(setup)?;
            keys.push(OfferDeviceKey {
                device_jid: to
                    .attr("jid")
                    .ok_or_else(setup)?
                    .parse()
                    .map_err(|_| setup())?,
                enc_type: enc.attr("type").ok_or_else(setup)?.to_owned(),
                ciphertext: enc.bytes().ok_or_else(setup)?.to_vec(),
            });
        }
        let ring_devices = keys.iter().map(|k| k.device_jid.clone()).collect();
        Ok(DirectCallKeys {
            device_keys: keys,
            ring_devices,
            device_identity: packet
                .child("device-identity")
                .and_then(|n| n.bytes())
                .map(|b| b.to_vec()),
        })
    }

    async fn decrypt(&self, peer: &Jid, kind: EncType, data: &[u8]) -> Result<Vec<u8>, CallError> {
        let base = peer.to_non_ad_string();
        if !group::valid_member(&base) || data.is_empty() || data.len() > 65536 {
            return Err(setup());
        }
        let device = u32::from(peer.device);
        let payload = data.to_vec();
        self.store(move |db, _| {
            let failed = || CallError::SignalProtocol("Invalid call envelope".into());
            let mut session = signal::load_session(db, &base, device).unwrap_or_default();
            let (message, consumed) = match kind {
                EncType::Message => (
                    signal::decrypt_signal_message(&mut session, &payload).map_err(|_| failed())?,
                    None,
                ),
                EncType::PreKeyMessage => {
                    let pk =
                        crate::pipeline::payload_prekey_message(&payload).ok_or_else(failed)?;
                    let lookup = build_prekey_lookup(db, &pk).ok_or_else(failed)?;
                    let message = signal::receive_prekey_message(&mut session, &pk, &lookup)
                        .map_err(|_| failed())?;
                    (message, pk.pre_key_id.filter(|k| *k > 0))
                }
                _ => return Err(failed()),
            };
            let key = format!("session:{}", signal::session_key(&base, device));
            db.commit_incoming_call(
                &key,
                &serde_json::to_string(&session).map_err(|_| setup())?,
                consumed,
            )
            .map_err(|_| setup())?;
            Ok(MessageUtils::pad_message_v2(message))
        })
        .await
    }
    async fn read_token(&self, peer: &Jid) -> Result<Option<Vec<u8>>, CallError> {
        let shared = self.shared.upgrade().ok_or_else(setup)?;
        let db = db_of(&shared);
        let id = peer.to_non_ad_string();
        let lookup = |id: &str| {
            let value = db.load_pref(&format!("tc-call:{id}")).ok()?;
            let (ts, raw) = value.split_once(':')?;
            if ts.parse::<i64>().ok()? < tctoken::tc_token_expiration_cutoff() {
                return None;
            }
            hex::decode(raw).ok()
        };
        Ok(lookup(&id).or_else(|| lookup(&db.load_pref(&format!("number:{id}")).ok()?)))
    }
    async fn issue_token(&self, peer: &Jid) {
        let _ = self.issue(peer).await;
    }
    async fn send_node(&self, node: Node) -> Result<(), CallError> {
        let (sent, rx) = oneshot::channel();
        self.tx
            .send(Cmd::CallNode {
                node: outbound(node),
                sent,
            })
            .map_err(|_| setup())?;
        if rx.await.unwrap_or(false) {
            Ok(())
        } else {
            Err(setup())
        }
    }
    fn watch_ack(&self, id: &str) -> Result<CallAckFuture, CallError> {
        let (tx, rx) = oneshot::channel();
        let mut waits = self.waiters.lock().unwrap();
        if waits.len() >= 64 || waits.contains_key(id) {
            return Err(setup());
        }
        waits.insert(id.into(), tx);
        let lease = DropAck(self.waiters.clone(), id.into());
        Ok(Box::pin(async move {
            let _lease = lease;
            rx.await.map_err(|_| setup())
        }))
    }
}

#[async_trait::async_trait]
impl MediaBackendHost for Host {
    fn is_connected(&self) -> bool {
        DirectCallHost::is_connected(self)
    }
    fn call_registry(&self) -> Arc<CallRegistry> {
        self.state.registry().clone()
    }
    async fn relay_transport_factory(
        &self,
        relay: &RelayEndpointParams,
    ) -> Result<Arc<dyn RelayTransportFactory>, CallError> {
        Ok(Arc::new(RelayMediaChannelFactory::new(
            relay.addr,
            self.runtime(),
        )))
    }
    async fn terminate_after_media_loss(&self, id: &str, peer: &Jid, creator: &Jid) {
        whatsapp_rust::voip::facade::send_answer_terminate(self, id, peer, creator).await;
    }
}
