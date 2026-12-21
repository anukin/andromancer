package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessRelationTest {
    @Test fun namedAppCanDescribeTheEntryFirst() {
        for (action in listOf("Build", "Create", "Make", "Develop", "Set up", "Put together", "Launch"))
            for (relation in listOf("with Tours linked to Schools", "with Tours associated with Schools",
                "connecting Tours with Schools", "tracking Tours under Schools", "linking Tours to Schools",
                "with Tours tied to Schools", "to track Tours for Schools", "with Tours for Schools")) {
                val request = "$action Hill Top for my guide service, $relation. Record the fee per tour."
                val brief = (linkedTool(request, PhoneModel.QWEN3) as? BusinessBuilder)?.generating?.brief
                assertEquals(request, "Hill Top", brief?.title)
                assertEquals(request, "Schools", brief?.owners)
                assertEquals(request, "Tours", brief?.entries)
                assertEquals(request, BusinessPrice.FEE, brief?.pricing)
            }
    }

    @Test fun ordinaryAndPairsDoNotSwallowTheOpeningSentence() {
        val text = "Create Hill Top for my guide business, tracking Schools and Tours. Add the fee per tour."
        val app = requireNotNull((linkedTool(text) as? BusinessBuilder)?.draft?.design)
        assertEquals("Schools", app.linked?.parents)
        assertEquals("Tours", app.linked?.children)
    }

    @Test fun aPricePerUnitIsNotAChartDimension() {
        val text = "Build a business app. Track farms and loads. Calculate each load from the bag count and price per bag."
        val app = requireNotNull(BusinessBuilder(text).draft?.design)
        assertTrue(app.linked!!.charts.isEmpty())
        assertEquals("quantity * price", app.linked!!.formula)
        val withChart = BusinessBuilder("$text Show weekly earnings.")
        assertEquals(ChartGroup.WEEK, withChart.draft?.design?.linked?.charts?.single()?.group)
    }

    @Test fun weeklyReportsAndUnsupportedGroupingsKeepTheirChecks() {
        val phrase = "Build a business app. Track families and visits with a fee."
        assertNull(BusinessBuilder("$phrase Calculate the fee by postcode.").draft)
        assertNull(BusinessBuilder("$phrase Calculate weekly earnings by customer.").draft)
        assertFalse(businessRequest("Launch Hill Top"))
        assertFalse(businessRequest("Show me Tours linked to Schools"))
        assertFalse(businessRequest("Build a counter for steps and miles"))
        assertFalse(businessRequest("Launch a podcast for my phone"))
        assertTrue(linkedTool("Create a linked app with authors and books. Authors have name. Books have title and price.") is LinkedTool)
    }
}
