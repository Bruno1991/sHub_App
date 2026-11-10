package com.saile.shub.feature.camera

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex

/**
 * Onde a foto e o vídeo terminam de ser salvos. Vive com o processo, não com a tela: voltar, abrir a galeria ou sair
 * do sFoto logo depois do disparo não cancela o salvamento (nem deixa o quadro da câmera sem fechar).
 */
internal object CaptureSaver {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Uma foto em resolução máxima por vez na memória (cada uma tem dezenas de MB). */
    val photoLock = Mutex()
}
