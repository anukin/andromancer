package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessBuilderRoutingTest {
    private val request = "Build me a pottery studio app. Track members and classes. Keep invoices for each class."

    @Test fun aBusinessDescriptionOpensAnAppBuilderOnHomeAndInCreate() {
        for (model in listOf(null, PhoneModel.QWEN3)) {
            assertNotNull("A business request fell through to a generic form", linkedTool(request, model))
        }
    }

    @Test fun aBusinessRequestWithAnExternalActionStaysInLocalReview() {
        val result = linkedTool("$request Then send invoices to everyone.", PhoneModel.QWEN3)
        assertNotNull("Never pass this composite request to a generic generator", result)
        assertFalse(result is LinkedModelTool)
    }

    @Test fun anExistingBookingOrCounterRequestKeepsItsOwnPath() {
        assertNull(linkedTool("Build a salon appointment calendar"))
        assertNull(linkedTool("Make a lap counter"))
        assertNull(linkedTool("Show business results"))
    }
}
