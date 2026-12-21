package dev.andromancer.launcher

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase

private const val PRICING_CHANGED = "Checkout pricing changed. Review it again."

internal class CheckoutPricingReview private constructor(
    private val issuer: AppStore,
    private val book: SavedDesign,
    private val before: CheckoutPricingSettings,
    val policy: CheckoutPricingPolicy?,
) {
    fun save(store: AppStore): CheckoutPricingSettings {
        require(issuer === store) { PRICING_CHANGED }
        return store.forDesign(book, writing = true) {
            require(readCheckoutPricing(book.id) == before) { PRICING_CHANGED }
            require(before.generation < Long.MAX_VALUE) { "This book has reached its pricing revision limit." }
            val next = CheckoutPricingSettings(before.generation + 1, policy)
            installCheckoutPricing()
            val values = ContentValues().apply {
                put("generation", next.generation)
                put("visit_interval", policy?.every)
                put("basis_points", policy?.basisPoints)
                put("service", policy?.service)
            }
            if (before.generation == 0L) {
                values.put("app_id", book.id)
                check(insertOrThrow("checkout_pricing", null, values) == book.id)
            } else {
                check(update("checkout_pricing", values, "app_id=?", arrayOf(book.id.toString())) == 1)
            }
            next
        }
    }

    companion object {
        fun read(store: AppStore, book: SavedDesign, expected: CheckoutPricingSettings, policy: CheckoutPricingPolicy?) =
            store.forDesign(book, writing = false) {
                require(book.definition.appointments != null) { "Select an appointment book." }
                val current = readCheckoutPricing(book.id)
                require(current == expected) { PRICING_CHANGED }
                require(current.policy != policy) { "Change the interval, discount or service first." }
                CheckoutPricingReview(store, book, current, policy)
            }
    }
}

internal fun AppStore.checkoutPricing(book: SavedDesign): CheckoutPricingSettings = forDesign(book, writing = false) {
    require(book.definition.appointments != null) { "Select an appointment book." }
    readCheckoutPricing(book.id)
}

internal fun AppStore.reviewCheckoutPricing(
    book: SavedDesign, expected: CheckoutPricingSettings, policy: CheckoutPricingPolicy?,
): CheckoutPricingReview = CheckoutPricingReview.read(this, book, expected, policy)

private fun SQLiteDatabase.installCheckoutPricing() {
    // Keep the generation after removal so a revoke and re-approval cannot revive a checkout.
    execSQL("""CREATE TABLE IF NOT EXISTS checkout_pricing (
        app_id INTEGER PRIMARY KEY REFERENCES apps(id) ON DELETE CASCADE,
        generation INTEGER NOT NULL CHECK(generation > 0),
        visit_interval INTEGER CHECK(visit_interval BETWEEN 1 AND $BOOK_MAX_VISITS),
        basis_points INTEGER CHECK(basis_points BETWEEN 1 AND 10000),
        service TEXT CHECK(length(service) BETWEEN 1 AND 80),
        CHECK((visit_interval IS NULL) = (basis_points IS NULL)),
        CHECK(visit_interval IS NOT NULL OR service IS NULL))""")
}

private fun SQLiteDatabase.readCheckoutPricing(appId: Long): CheckoutPricingSettings {
    val installed = rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='checkout_pricing'", null)
        .use { it.moveToFirst() }
    if (!installed) return CheckoutPricingSettings()
    return rawQuery("SELECT generation,visit_interval,basis_points,service FROM checkout_pricing WHERE app_id=?",
        arrayOf(appId.toString())).use { row ->
        if (!row.moveToFirst()) return@use CheckoutPricingSettings()
        val policy = if (row.isNull(1)) null else CheckoutPricingPolicy(row.getInt(1), row.getInt(2), row.getString(3))
        CheckoutPricingSettings(row.getLong(0), policy)
    }
}

internal fun SQLiteDatabase.quoteCheckout(appId: Long, visit: Visit): CheckoutPrice {
    val settings = readCheckoutPricing(appId)
    val service = settings.policy?.service
    val filter = if (service == null) "" else " AND service=?"
    val scope = arrayOf(appId.toString(), visit.person.id.toString())
    val completed = rawQuery(
        "SELECT count(*) FROM bookings WHERE app_id=? AND profile_id=? AND status='COMPLETED'$filter",
        if (service == null) scope else scope + service,
    ).use { row ->
        check(row.moveToFirst())
        row.getInt(0)
    }
    return settings.quote(visit.cents, completed, visit.service)
}
