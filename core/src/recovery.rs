//! One-time offline migration and verified, per-account online snapshots.
use crate::store::Store;
use rusqlite::{Connection, OpenFlags, OptionalExtension};
use std::{fs, path::Path, time::Duration};
type Result<T> = std::result::Result<T, Box<dyn std::error::Error>>;
const LIVE: &str = "exwa75.db";
fn valid(db: &Connection) -> Result<bool> {
    Ok(
        db.query_row("PRAGMA integrity_check(1)", [], |r| r.get::<_, String>(0))? == "ok"
            && !db.prepare("PRAGMA foreign_key_check")?.exists([])?,
    )
}
fn synced(file: &Path) -> Result<()> {
    fs::File::open(file)?.sync_all()?;
    fs::File::open(file.parent().ok_or("missing parent")?)?.sync_all()?;
    Ok(())
}
fn reset_stage(dir: &Path, name: &str) -> Result<()> {
    for ext in ["", "-wal", "-shm", "-journal"] {
        let path = dir.join(format!("{name}{ext}"));
        if path.try_exists()? {
            fs::remove_file(path)?;
        }
    }
    Ok(())
}
fn corrupt(e: &rusqlite::Error) -> bool {
    matches!(
        e.sqlite_error_code(),
        Some(rusqlite::ErrorCode::DatabaseCorrupt)
    )
}
// A broken internal page must not abort every subsequent chat. Split failed
// ranges and use primary-index rowids as a second route to readable records.
fn rebuild(src: &Connection, stage: &Path) -> Result<usize> {
    let path = stage.to_str().ok_or("path")?;
    drop(Store::open(path)?);
    let mut out = Connection::open(stage)?;
    out.execute_batch("PRAGMA journal_mode=DELETE; PRAGMA synchronous=FULL;")?;
    let tx = out.transaction()?;
    let mut gaps = 0usize;
    for table in [
        "prefs",
        "identity",
        "sessions",
        "chats",
        "messages",
        "message_timers",
        "status_views",
        "pending_photos",
        "edit_history",
        "sync_queue",
        "status_targets",
    ] {
        let cols = |db: &Connection| -> rusqlite::Result<Vec<String>> {
            let mut st = db.prepare(&format!("PRAGMA table_info({table})"))?;
            let v = st.query_map([], |r| r.get(1))?.collect();
            v
        };
        let from = cols(src)?;
        if from.is_empty() && !matches!(table, "messages" | "chats" | "prefs") {
            continue;
        }
        let names = cols(&tx)?
            .into_iter()
            .filter(|n| from.contains(n))
            .collect::<Vec<_>>();
        if names.is_empty() {
            return Err("missing schema".into());
        }
        let rowid = if table == "status_views" {
            ""
        } else {
            "rowid,"
        };
        let fields = format!("{rowid}{}", names.join(","));
        let n = names.len() + usize::from(!rowid.is_empty());
        let qs = vec!["?"; n].join(",");
        let mut insert = tx.prepare(&format!(
            "INSERT INTO {table}({fields}) VALUES({qs}) ON CONFLICT DO NOTHING"
        ))?;
        let mut scan = |suffix: &str| -> rusqlite::Result<()> {
            let mut st = src.prepare(&format!(
                "SELECT {fields} FROM {table} NOT INDEXED {suffix}"
            ))?;
            let mut rows = st.query([])?;
            while let Some(r) = rows.next()? {
                let values = (0..n)
                    .map(|i| r.get_ref(i))
                    .collect::<rusqlite::Result<Vec<_>>>()?;
                if table == "prefs"
                    && values[1]
                        .as_str()
                        .is_ok_and(|k| k.len() == 32 && k.bytes().all(|b| b.is_ascii_hexdigit()))
                    && values[2]
                        .as_str()
                        .is_ok_and(|s| s.ends_with("@lid") || s.ends_with("@s.whatsapp.net"))
                {
                    continue;
                }
                insert.execute(rusqlite::params_from_iter(values))?;
            }
            Ok(())
        };
        if let Err(e) = scan("") {
            if !corrupt(&e) || rowid.is_empty() {
                return Err(e.into());
            }
            let upper = src
                .query_row(
                    &format!(
                        "SELECT max(+rowid) FROM {table} INDEXED BY sqlite_autoindex_{table}_1"
                    ),
                    [],
                    |r| r.get::<_, i64>(0),
                )
                .unwrap_or(i64::MAX);
            let mut ranges = vec![(1i64, upper)];
            let mut attempts = 0;
            while let Some((lo, hi)) = ranges.pop() {
                attempts += 1;
                if attempts > 12000 {
                    return Err("too many broken pages".into());
                }
                if let Err(err) = scan(&format!("WHERE rowid BETWEEN {lo} AND {hi}")) {
                    if !corrupt(&err) {
                        return Err(err.into());
                    }
                    if hi == lo {
                        gaps += 1;
                        continue;
                    }
                    let mid = lo + (hi - lo) / 2;
                    ranges.push((mid + 1, hi));
                    ranges.push((lo, mid));
                }
            }
        }
        drop(insert);
        if matches!(table, "messages" | "chats" | "prefs") {
            let count: i64 =
                tx.query_row(&format!("SELECT count(*) FROM {table}"), [], |r| r.get(0))?;
            let indexed = src
                .query_row(
                    &format!("SELECT count(*) FROM {table} INDEXED BY sqlite_autoindex_{table}_1"),
                    [],
                    |r| r.get::<_, i64>(0),
                )
                .ok();
            if indexed.is_some_and(|old| count * 100 < old * 95) {
                return Err("large recovery gap".into());
            }
            if let Some(old) = indexed {
                gaps += old.saturating_sub(count).max(0) as usize;
            }
        }
    }
    let credential = |db: &Connection| {
        db.query_row("SELECT v FROM prefs NOT INDEXED WHERE k='creds'", [], |r| {
            r.get::<_, String>(0)
        })
        .optional()
    };
    let restored = credential(&tx)?
        .filter(|v| !v.is_empty())
        .ok_or("no readable account identity")?;
    if let Ok(Some(original)) = credential(src) {
        if original != restored {
            return Err("identity mismatch".into());
        }
    }
    tx.commit()?;
    if !valid(&out)? {
        return Err("failed validation".into());
    }
    Ok(gaps)
}
pub fn prepare(path: &str) -> Result<()> {
    let dst = Path::new(path);
    if dst.file_name().and_then(|n| n.to_str()) != Some(LIVE) {
        return Ok(());
    }
    let dir = dst.parent().ok_or("missing directory")?;
    if dst.try_exists()? {
        return Ok(());
    }
    if dir.join("migration75.done").try_exists()? || dir.join("exwa75.db-wal").try_exists()? {
        return Err("missing active store".into());
    }
    let base = if !dir.join("exwa.db").try_exists()? && dir.join("exwa.db.corrupt").try_exists()? {
        "exwa.db.corrupt"
    } else {
        "exwa.db"
    };
    let original = dir.join(base);
    if !original.try_exists()? {
        if dir.join("exwa.db.corrupt").try_exists()? || dir.join("exwa.db-wal").try_exists()? {
            return Err("orphan store".into());
        }
        return Ok(());
    }
    // No readers or writers in this version open the original. Work on a copy
    // so replaying the WAL and rebuilding indexes never changes the original.
    let work = dir.join("restore75.tmp");
    let stage = dir.join("stage75.tmp");
    reset_stage(dir, "restore75.tmp")?;
    reset_stage(dir, "stage75.tmp")?;
    fs::copy(original, &work)?;
    for suffix in ["-wal", "-journal"] {
        let old = dir.join(format!("{base}{suffix}"));
        if old.try_exists()? {
            fs::copy(old, dir.join(format!("restore75.tmp{suffix}")))?;
        }
    }
    if work.metadata()?.len() == 0 && !dir.join("restore75.tmp-wal").exists() {
        return Err("empty source".into());
    }
    let db = Connection::open(&work)?;
    db.execute_batch("PRAGMA wal_checkpoint(TRUNCATE); PRAGMA journal_mode=DELETE;")?;
    if !db
        .prepare("SELECT 1 FROM sqlite_master WHERE type='table' AND name='prefs'")?
        .exists([])?
    {
        return Err("no account schema".into());
    }
    let (ready, report) = if valid(&db).unwrap_or(false) {
        (work.clone(), "verified".to_string())
    } else {
        let gaps = rebuild(&db, &stage)?;
        (stage, format!("rebuilt gaps={gaps}"))
    };
    drop(db);
    synced(&ready)?;
    fs::write(dir.join("migration75.report"), report)?;
    fs::rename(&ready, dst)?;
    synced(dst)?;
    fs::write(dir.join("migration75.done"), b"1")?;
    reset_stage(dir, "restore75.tmp")?;
    Ok(())
}

fn snapshot(path: &Path) -> Result<()> {
    let dir = path.parent().ok_or("missing directory")?;
    let current = dir.join("verified75.db");
    if current
        .metadata()
        .and_then(|m| m.modified())
        .ok()
        .and_then(|t| t.elapsed().ok())
        .is_some_and(|age| age < Duration::from_secs(6 * 3600))
    {
        return Ok(());
    }
    let src = Connection::open_with_flags(path, OpenFlags::SQLITE_OPEN_READ_ONLY)?;
    if !src
        .prepare("SELECT 1 FROM prefs WHERE k='creds' AND length(v)>0")?
        .exists([])?
    {
        return Ok(());
    }
    reset_stage(dir, "backup75.tmp")?;
    let tmp = dir.join("backup75.tmp");
    let mut out = Connection::open(&tmp)?;
    rusqlite::backup::Backup::new(&src, &mut out)?.run_to_completion(
        256,
        Duration::from_millis(10),
        None,
    )?;
    out.execute_batch("PRAGMA journal_mode=DELETE;")?;
    if !valid(&out)? {
        return Err("invalid backup".into());
    }
    drop(out);
    synced(&tmp)?;
    if current.try_exists()? {
        fs::rename(&current, dir.join("prior75.db"))?;
    }
    fs::rename(tmp, &current)?;
    synced(&current)
}
pub fn schedule(path: String) {
    if !path.ends_with("/exwa75.db") {
        return;
    }
    let _ = std::thread::Builder::new()
        .name("exwa-backup".into())
        .spawn(move || loop {
            if snapshot(Path::new(&path)).is_err() {
                log::warn!("Verified backup deferred");
            }
            std::thread::sleep(Duration::from_secs(1800));
        });
}

#[cfg(test)]
mod tests {
    use super::*;
    fn fixture(name: &str) -> std::path::PathBuf {
        let d = std::env::temp_dir().join(format!(
            "exwa75-{}-{}-{}",
            name,
            std::process::id(),
            crate::pipeline::now_millis()
        ));
        fs::create_dir(&d).unwrap();
        let p = d.join("exwa.db");
        let db = Store::open(p.to_str().unwrap()).unwrap();
        db.save_pref("creds", "test-identity").unwrap();
        drop(db);
        let con = Connection::open(p).unwrap();
        con.execute_batch(
            "WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM n WHERE i<1000)
    INSERT INTO messages(id,chat_id,ts,body) SELECT 'm'||i,'test',i,hex(randomblob(250)) FROM n;",
        )
        .unwrap();
        d
    }
    #[test]
    fn preserve_and_rotate() {
        let d = fixture("ok");
        let live = d.join(LIVE);
        let old = fs::read(d.join("exwa.db")).unwrap();
        prepare(live.to_str().unwrap()).unwrap();
        snapshot(&live).unwrap();
        assert_eq!(old, fs::read(d.join("exwa.db")).unwrap());
        assert!(valid(&Connection::open(d.join("verified75.db")).unwrap()).unwrap());
        let c = Connection::open(&live).unwrap();
        c.execute("UPDATE prefs SET v='new' WHERE k='creds'", [])
            .unwrap();
        prepare(live.to_str().unwrap()).unwrap();
        assert_eq!(
            c.query_row("SELECT v FROM prefs WHERE k='creds'", [], |r| r
                .get::<_, String>(0))
                .unwrap(),
            "new"
        );
        fs::remove_dir_all(d).unwrap();
    }
    #[test]
    fn wal_replay() {
        let d = fixture("wal");
        let src = Connection::open(d.join("exwa.db")).unwrap();
        src.execute_batch("PRAGMA journal_mode=WAL; INSERT INTO messages(id,chat_id,ts) VALUES('pending','test',1)").unwrap();
        let live = d.join(LIVE);
        prepare(live.to_str().unwrap()).unwrap();
        let check = Connection::open(live).unwrap();
        assert!(check
            .prepare("SELECT 1 FROM messages WHERE id='pending'")
            .unwrap()
            .exists([])
            .unwrap());
        drop(src);
        fs::remove_dir_all(d).unwrap();
    }
    #[test]
    fn broken_leaf() {
        let d = fixture("damage");
        let p = d.join("exwa.db");
        let db = Connection::open(&p).unwrap();
        let page: usize = db
            .query_row(
                "SELECT rootpage FROM sqlite_master WHERE name='messages'",
                [],
                |r| r.get::<_, i64>(0).map(|v| v as usize),
            )
            .unwrap();
        let size: usize = db
            .query_row("PRAGMA page_size", [], |r| {
                r.get::<_, i64>(0).map(|v| v as usize)
            })
            .unwrap();
        drop(db);
        let mut bytes = fs::read(&p).unwrap();
        let root = (page - 1) * size;
        let cell =
            root + u16::from_be_bytes(bytes[root + 12..root + 14].try_into().unwrap()) as usize;
        let child = u32::from_be_bytes(bytes[cell..cell + 4].try_into().unwrap()) as usize;
        bytes[(child - 1) * size] = 0;
        fs::write(&p, &bytes).unwrap();
        let live = d.join(LIVE);
        prepare(live.to_str().unwrap()).unwrap();
        let c = Connection::open(&live).unwrap();
        assert!(valid(&c).unwrap());
        let n: i64 = c
            .query_row("select count(*) from messages", [], |r| r.get(0))
            .unwrap();
        assert!((980..1000).contains(&n));
        assert_eq!(fs::read(p).unwrap(), bytes);
        fs::remove_dir_all(d).unwrap();
    }
}

#[test]
fn recovery_queue_survives_reopen_and_verified_snapshot() {
    let dir=std::env::temp_dir().join(format!("recovery-queue-{}-{}",std::process::id(),crate::pipeline::now_millis()));
    fs::create_dir(&dir).unwrap();
    let path=dir.join("exwa75.db");
    let open=||Store::open(path.to_str().unwrap()).unwrap();
    {
        let db=open();
        db.save_pref("creds","fixture").unwrap();
        for n in 0..48 {
            db.enqueue_history("one",&n.to_string(),&vec![n;256*1024]).unwrap();
        }
        db.enqueue_history("two","35",b"other account").unwrap();
        for n in 0..35 { db.finish_history("one",&n.to_string()).unwrap(); }
    }
    {
        let db=open();
        assert_eq!(db.history_keys("one").unwrap().len(),13);
        assert_eq!(db.history_payload("one","35").unwrap(),vec![35;256*1024]);
        assert_eq!(db.history_payload("two","35").unwrap(),b"other account");
        snapshot(&path).unwrap();
        for n in 35..48 { db.finish_history("one",&n.to_string()).unwrap(); }
    }
    assert!(open().history_keys("one").unwrap().is_empty());
    let backup=Connection::open_with_flags(dir.join("verified75.db"),OpenFlags::SQLITE_OPEN_READ_ONLY).unwrap();
    assert!(valid(&backup).unwrap());
    assert_eq!(backup.query_row("SELECT COUNT(*) FROM sync_queue WHERE owner='one'",[],|r|r.get::<_,i64>(0)).unwrap(),13);
    drop(backup);
    fs::remove_dir_all(dir).unwrap();
}
