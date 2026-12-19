package com.appsweep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PurchasesTest {
    private val purchaseHistory = """
        [
          {"purchaseHistory": {"invoicePrice": "${'$'}6.99", "paymentMethodTitle": "Visa-1234",
            "doc": {"documentType": "Android Apps", "title": "Stardew Valley"},
            "purchaseTime": "2021-03-04T10:00:00.000Z"}},
          {"purchaseHistory": {"invoicePrice": "${'$'}4.99",
            "doc": {"documentType": "Android Apps", "title": "Monument Valley 2: Panoramic Edition"},
            "purchaseTime": "2020-01-01T10:00:00.000Z"}},
          {"purchaseHistory": {"invoicePrice": "${'$'}0.99",
            "doc": {"documentType": "In App Item", "title": "500 Gems (Clash Royale)"},
            "purchaseTime": "2022-05-01T10:00:00.000Z"}},
          {"purchaseHistory": {"invoicePrice": "${'$'}1.99",
            "doc": {"documentType": "In App Item", "title": "1000 Gems (Clash Royale)"},
            "purchaseTime": "2022-06-01T10:00:00.000Z"}},
          {"purchaseHistory": {"invoicePrice": "${'$'}0.00",
            "doc": {"documentType": "Android Apps", "title": "Free Promo Game"},
            "purchaseTime": "2022-06-01T10:00:00.000Z"}},
          {"purchaseHistory": {"invoicePrice": "${'$'}9.99",
            "doc": {"documentType": "Book", "title": "Some Novel"},
            "purchaseTime": "2022-06-01T10:00:00.000Z"}}
        ]
    """.trimIndent()

    private val orderHistory = """
        [{"orderHistory": {"orderId": "GPA.1", "totalPrice": "${'$'}6.99",
          "lineItem": [{"doc": {"documentType": "Android Apps", "title": "Stardew Valley"}}]}}]
    """.trimIndent()

    private fun app(pkg: String, label: String) = AppEntry(
        packageName = pkg, label = label, isSystem = false, categoryTitle = null, isGame = false,
        appBytes = 0, dataBytes = 0, cacheBytes = 0, sizeKnown = true, lastUsed = 0,
        foregroundMillis = 0, firstInstallTime = 0, installer = AppEntry.PLAY_STORE,
    )

    private val installed = listOf(
        app("com.chucklefish.stardewvalley", "Stardew Valley"),
        app("com.ustwo.monumentvalley2", "Monument Valley 2"),
        app("com.supercell.clashroyale", "Clash Royale"),
        app("com.example.freepromo", "Free Promo Game"),
        app("com.example.other", "Other App"),
    )

    @Test
    fun parsesAppAndInAppPurchases_skipsFreeAndBooks() {
        val recs = TakeoutParser.parseJson(purchaseHistory)
        assertEquals(4, recs.size)
        assertEquals(2, recs.count { it.kind == PurchaseRecord.Kind.APP })
        assertEquals(2, recs.count { it.kind == PurchaseRecord.Kind.IN_APP })
        assertEquals("\$6.99", recs.first { it.title == "Stardew Valley" }.price)
    }

    @Test
    fun matchesByTitleSubtitleAndParenthesizedAppName() {
        val paid = PurchaseMatcher.match(TakeoutParser.parseJson(purchaseHistory), installed)
        assertEquals("\$6.99", paid["com.chucklefish.stardewvalley"]?.appPrice)
        assertEquals("\$4.99", paid["com.ustwo.monumentvalley2"]?.appPrice)
        val royale = paid.getValue("com.supercell.clashroyale")
        assertNull(royale.appPrice)
        assertEquals(2, royale.inAppCount)
        assertNull(paid["com.example.freepromo"])
        assertNull(paid["com.example.other"])
    }

    @Test
    fun orderLineItemsInheritTotalPrice() {
        val recs = TakeoutParser.parseJson(orderHistory)
        assertEquals(1, recs.size)
        assertEquals("\$6.99", recs[0].price)
    }

    @Test
    fun zipPrefersPurchaseHistoryOverOrders() {
        val zip = ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { z ->
                fun put(name: String, text: String) {
                    z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry()
                }
                put("Takeout/Google Play Store/Purchase History.json", purchaseHistory)
                put("Takeout/Google Play Store/Order History.json", orderHistory)
                put("Takeout/Google Play Store/Library.json",
                    """[{"libraryDoc": {"doc": {"documentType": "Android Apps", "title": "Other App"}}}]""")
            }
        }.toByteArray()
        val recs = TakeoutParser.parseZip(ByteArrayInputStream(zip))
        assertEquals(4, recs.size)
        assertTrue(recs.none { it.title == "Other App" })
    }

    @Test
    fun ordersUsedWhenNoPurchaseHistory() {
        val recs = TakeoutParser.parseFiles(listOf("Order History.json" to orderHistory))
        assertEquals(1, recs.size)
    }

    @Test
    fun packageIdInDocWinsOverTitle() {
        val json = """[{"purchaseHistory": {"invoicePrice": "€2,99",
            "doc": {"documentType": "ANDROID_APP", "title": "Renamed On Play", "docid": "com.example.other"}}}]"""
        val paid = PurchaseMatcher.match(TakeoutParser.parseJson(json), installed)
        assertEquals("€2,99", paid["com.example.other"]?.appPrice)
    }

    @Test
    fun nestedMoneyObjectAndUnknownType() {
        val json = """{"purchases": [{"price": {"amount": "3.49", "currency": "USD"},
            "doc": {"title": "Stardew Valley™"}}]}"""
        val paid = PurchaseMatcher.match(TakeoutParser.parseJson(json), installed)
        assertEquals("USD 3.49", paid["com.chucklefish.stardewvalley"]?.appPrice)
    }

    @Test
    fun helpers() {
        assertTrue(TakeoutParser.isZeroPrice("Rp 0"))
        assertTrue(TakeoutParser.isZeroPrice("\$0.00"))
        assertTrue(!TakeoutParser.isZeroPrice("\$0.99"))
        assertEquals("Clash Royale", PurchaseMatcher.parenthesized("500 Gems (Clash Royale)"))
        assertEquals("Monument Valley 2", PurchaseMatcher.stripSubtitle("Monument Valley 2: Panoramic"))
        assertEquals("pokemongo", PurchaseMatcher.normalize("Pokémon GO"))
        assertNull(TakeoutParser.kindOf("Movie"))
    }

    @Test
    fun garbageInputYieldsNothing() {
        assertEquals(0, TakeoutParser.parseJson("not json").size)
        assertEquals(0, TakeoutParser.parseJson("{}").size)
    }
}
