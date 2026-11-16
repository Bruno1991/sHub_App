package com.saile.shub.feature.sync

import com.saile.shub.core.common.Formats
import com.saile.shub.data.device.DeniedException
import com.saile.shub.data.device.HttpStatusException
import com.saile.shub.data.device.NoNetworkException
import com.saile.shub.data.device.NoWifiException
import com.saile.shub.data.packages.CorruptDownloadException
import com.saile.shub.data.packages.LinkGoneException
import com.saile.shub.data.packages.ManifestRejectedException
import com.saile.shub.data.packages.NoSpaceException
import com.saile.shub.data.packages.isNoSpaceError
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Erro → texto para o usuário, sempre em pt-BR e dizendo o que fazer (função pura, testada). Mensagens técnicas em
 * inglês do sistema (ENOSPC, timeout, SSL) nunca chegam à tela.
 */
object UserMessages {
    fun of(e: Throwable): String = when (e) {
        is NoSpaceException ->
            "Sem espaço no aparelho: faltam ${Formats.bytes((e.needed - e.free).coerceAtLeast(0))}. " +
                "Libere espaço (fotos, vídeos ou municípios que não usa) e tente de novo."
        is NoWifiException -> "Sem Wi-Fi. A atualização automática só acontece no Wi-Fi sem cobrança."
        is NoNetworkException -> "Sem internet. Conecte ao Wi-Fi ou aos dados móveis e tente de novo."
        is ManifestRejectedException -> "Dados recusados: assinatura inválida. Avise o responsável pelos dados."
        is CorruptDownloadException -> "Um arquivo chegou corrompido e foi descartado. Tente de novo."
        is LinkGoneException -> "O arquivo mudou no servidor (publicação nova). Verifique as atualizações de novo."
        is DeniedException -> "O servidor recusou o pedido (${e.status}). Tente de novo mais tarde."
        is HttpStatusException ->
            if (e.status == 503) "O servidor está ocupado ou o limite de uso do Drive foi atingido (pode levar algumas horas). Tente de novo mais tarde; o que já foi baixado é aproveitado."
            else if (e.status >= 500) "O servidor está com problema agora (${e.status}). Tente de novo mais tarde."
            else "O servidor respondeu com erro (${e.status}). Tente de novo mais tarde."
        is SocketTimeoutException -> "A conexão ficou lenta demais. O que já foi baixado é aproveitado na próxima vez."
        is UnknownHostException, is ConnectException -> "Sem acesso ao servidor. Confira se a conexão tem internet."
        is SSLException -> "Conexão segura recusada. Confira a data e a hora do aparelho e a conexão."
        is IOException ->
            if (isNoSpaceError(e)) "Sem espaço no aparelho. Libere espaço e tente de novo."
            else "Falha de rede ou de arquivo. Tente de novo; o que já foi baixado é aproveitado."
        else -> "Não foi possível concluir. Tente de novo."
    }
}
