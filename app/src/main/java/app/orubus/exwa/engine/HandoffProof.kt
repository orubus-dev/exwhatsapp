package app.orubus.exwa.engine

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.orubus.exwa.Accounts
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/** Each slot has a distinct non-exportable signing key. The derived proof
 * may travel only inside the HTTPS request body for this session. */
internal object HandoffProof {
    @Synchronized
    fun derive(sid:String,pin:String,slot:Int=Accounts.slot):String {
        require(PairRelay.validHandoff(sid,pin) && slot in Accounts.range)
        val alias="exwa-resume-v1-"+slot
        val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        val key=store.getKey(alias,null) as? SecretKey ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256,"AndroidKeyStore").run{
                init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_SIGN)
                    .setDigests(KeyProperties.DIGEST_SHA256).setKeySize(256).build())
                generateKey()
            }
        val mac=Mac.getInstance("HmacSHA256")
        mac.init(key)
        return mac.doFinal("exwa-claim-v1/$slot/$sid/$pin".toByteArray())
            .joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
    }
}
