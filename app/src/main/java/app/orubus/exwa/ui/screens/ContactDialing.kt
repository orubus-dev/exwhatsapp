package app.orubus.exwa.ui.screens

import android.telephony.PhoneNumberUtils
import app.orubus.exwa.data.CoreBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.Locale

// Geographic calling prefixes from Google libphonenumber's CountryCodeToRegionCodeMap.
// https://github.com/google/libphonenumber/blob/master/java/libphonenumber/src/com/google/i18n/phonenumbers/CountryCodeToRegionCodeMap.java
// Resolve names in the device language. Shared prefixes remain distinct territories.
internal val dialingRegions by lazy {
    """
US1 AG1 AI1 AS1 BB1 BM1 BS1 CA1 DM1 DO1 GD1 GU1 JM1 KN1 KY1 LC1
MP1 MS1 PR1 SX1 TC1 TT1 VC1 VG1 VI1 RU7 KZ7 EG20 ZA27 GR30 NL31 BE32
FR33 ES34 HU36 IT39 VA39 RO40 CH41 AT43 GB44 GG44 IM44 JE44 DK45 SE46 NO47 SJ47
PL48 DE49 PE51 MX52 CU53 AR54 BR55 CL56 CO57 VE58 MY60 AU61 CC61 CX61 ID62 PH63
NZ64 SG65 TH66 JP81 KR82 VN84 CN86 TR90 IN91 PK92 AF93 LK94 MM95 IR98 SS211 MA212
EH212 DZ213 TN216 LY218 GM220 SN221 MR222 ML223 GN224 CI225 BF226 NE227 TG228 BJ229 MU230 LR231
SL232 GH233 NG234 TD235 CF236 CM237 CV238 ST239 GQ240 GA241 CG242 CD243 AO244 GW245 IO246 AC247
SC248 SD249 RW250 ET251 SO252 DJ253 KE254 TZ255 UG256 BI257 MZ258 ZM260 MG261 RE262 YT262 ZW263
NA264 MW265 LS266 BW267 SZ268 KM269 SH290 TA290 ER291 AW297 FO298 GL299 GI350 PT351 LU352 IE353
IS354 AL355 MT356 CY357 FI358 AX358 BG359 LT370 LV371 EE372 MD373 AM374 BY375 AD376 MC377 SM378
UA380 RS381 ME382 XK383 HR385 SI386 BA387 MK389 CZ420 SK421 LI423 FK500 BZ501 GT502 SV503 HN504
NI505 CR506 PA507 PM508 HT509 GP590 BL590 MF590 BO591 GY592 EC593 GF594 PY595 MQ596 SR597 UY598
CW599 BQ599 TL670 NF672 BN673 NR674 PG675 TO676 SB677 VU678 FJ679 PW680 WF681 CK682 NU683 WS685
KI686 NC687 TV688 PF689 TK690 FM691 MH692 KP850 HK852 MO853 KH855 LA856 BD880 TW886 MV960 LB961
JO962 SY963 IQ964 KW965 SA966 YE967 OM968 PS970 AE971 IL972 BH973 QA974 BT975 MN976 NP977 TJ992
TM993 AZ994 GE995 KG996 UZ998
    """.trim().split(Regex("\\s+")).associate { it.take(2) to it.drop(2) }
}

internal fun regionLabel(iso:String,locale:Locale=Locale.getDefault()):String =
    Locale("",iso).getDisplayCountry(locale).ifBlank{iso}

internal fun parseDialingInput(raw:String,preferred:String):Pair<String,String>? {
    val v=raw.trim()
    val international=when {
        v.startsWith("00")->"+"+v.drop(2)
        v.startsWith("+")->v
        else->return null
    }
    val digits=internationalNumber(international)?:return null
    val match=preferred.takeIf{iso->dialingRegions[iso]?.let{digits.startsWith(it)}==true}
        ?:dialingRegions.entries.firstOrNull{digits.startsWith(it.value)}?.key?:return null
    return match to digits.removePrefix(dialingRegions.getValue(match))
}

internal fun contactNumber(region:String,national:String):String? {
    val code=dialingRegions[region]?:return null
    if(national.isBlank() || national.any{it !in '0'..'9'})return null
    // Android handles national trunk prefixes and significant leading zeros.
    val formatted=PhoneNumberUtils.formatNumberToE164(national,region)
    if(formatted!=null && formatted.startsWith("+$code"))return internationalNumber(formatted)
    // A newer assignment may be absent from the phone's numbering data.
    // Never silently join an unrecognized trunk prefix to the calling code.
    if(national.startsWith("0"))return null
    return internationalNumber("+$code$national")
}

// A successful check may lack a linked identity. Only null means unconfirmed.
internal fun checkedRegistrationAlias(number:String,response:JSONObject):String? {
    if(internationalNumber("+$number")!=number || !response.optBoolean("ok"))return null
    val details=response.optJSONObject("result")?:return null
    if(!details.optBoolean("registered") || details.optString("jid")!=number+"@s.whatsapp.net")return null
    val alias=details.optString("lid")
    return alias.takeIf{it.isEmpty() || it.matches(Regex("[0-9]{1,20}@lid"))}
}

internal suspend fun checkSingleContact(number:String):String? {
    if(internationalNumber("+$number")!=number)return null
    return try {
        withTimeoutOrNull(12000) {
            checkedRegistrationAlias(number, CoreBus.request("contacts.registration", JSONObject().put("number",number)))
        }
    } catch(e:CancellationException){throw e}
    catch(_:Exception){null}
}
