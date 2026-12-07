package io.valroot.ui

import io.valroot.core.sources.SourceWorkflow
import kotlin.test.Test
import kotlin.test.assertEquals

class SupportedSourceDialogTest {
    @Test
    fun savedSetupWorkflowsRouteToTheirImplementedForms() {
        assertEquals(ProductDialog.ACCOUNT, SourceWorkflow.BITCOIN_ADDRESS.productDialog())
        assertEquals(ProductDialog.WALLET, SourceWorkflow.BITCOIN_PUBLIC_WALLET.productDialog())
        assertEquals(ProductDialog.ACTIVITY, SourceWorkflow.MANUAL_ACTIVITY.productDialog())
    }
}
