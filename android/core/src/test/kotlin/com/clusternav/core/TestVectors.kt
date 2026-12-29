package com.clusternav.core

import java.io.File

internal object TestVectors {
    val rideCoreResources: File
        get() = File(
            System.getProperty("rideCoreResourcesDir")
                ?: error("rideCoreResourcesDir system property not set")
        )

    val relayVectors: File
        get() = File(
            System.getProperty("relayVectorsDir")
                ?: error("relayVectorsDir system property not set")
        )

    val hudVectors: File
        get() = File(
            System.getProperty("hudVectorsDir")
                ?: error("hudVectorsDir system property not set")
        )
}
