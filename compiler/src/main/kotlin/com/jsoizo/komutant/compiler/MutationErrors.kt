package com.jsoizo.komutant.compiler

import org.jetbrains.kotlin.diagnostics.KtDiagnosticFactoryToRendererMap
import org.jetbrains.kotlin.diagnostics.KtSourcelessDiagnosticFactory
import org.jetbrains.kotlin.diagnostics.Severity
import org.jetbrains.kotlin.diagnostics.rendering.BaseSourcelessDiagnosticRendererFactory

internal val invalidSuppressionComment =
    KtSourcelessDiagnosticFactory("KOMUTANT_INVALID_SUPPRESSION_COMMENT", Severity.ERROR, MutationErrorMessages)

private object MutationErrorMessages : BaseSourcelessDiagnosticRendererFactory() {
    override val MAP by
        KtDiagnosticFactoryToRendererMap("Komutant") { it.put(invalidSuppressionComment, MESSAGE_PLACEHOLDER) }
}
