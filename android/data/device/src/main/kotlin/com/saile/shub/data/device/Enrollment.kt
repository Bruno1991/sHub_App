package com.saile.shub.data.device

import org.json.JSONObject

/** Ativação do aparelho a partir do código do link de convite. */
class Enrollment(private val identity: DeviceIdentity, private val http: SyncHttp, private val config: ServerConfig) {

    sealed interface Result {
        data class Success(val note: String) : Result
        data class Failure(val message: String) : Result
    }

    suspend fun enroll(code: String): Result {
        if (!DeviceIdentity.isValidInvite(code)) return Result.Failure("Link de convite inválido.")
        return try {
            if (identity.isEnrolled) identity.forget()
            val ts = System.currentTimeMillis()
            val body = JSONObject()
                .put("invite", code)
                .put("publicKey", identity.publicKeyBase64())
                .put("timestamp", ts.toString())
                .put("proof", identity.sign("enroll\n$code\n$ts"))
                .put("deviceName", identity.deviceName())
                .put("model", identity.model())
                .put("appVersion", config.appVersionName)
            val r = http.json("POST", "/enroll", body, signed = false)
            val id = r.optString("deviceId")
            if (!Regex("^[0-9a-f]{32}$").matches(id)) return Result.Failure("Resposta inválida do servidor.")
            identity.saveEnrollment(id, r.optString("note"))
            Result.Success(r.optString("note"))
        } catch (e: NoWifiException) {
            Result.Failure("Conecte-se a um Wi-Fi para ativar.")
        } catch (e: DeniedException) {
            Result.Failure(e.message ?: "Convite recusado.")
        } catch (e: Exception) {
            Result.Failure(e.message ?: "Falha na ativação.")
        }
    }
}
