package dev.andromancer.launcher

internal data class ArchivedStock(val row: Int, val reorder: Long?, val movements: List<StockMovement>)

internal fun validateStockArchive(
    definition: Definition, rows: List<ArchivedRow>, stock: List<ArchivedStock>, limits: ArchiveLimits,
) {
    if (stock.isEmpty()) return
    require(definition.stockKey() != null && stock.size <= rows.size) { BAD_ARCHIVE }
    val units = requireNotNull(definition.form?.adjust) { BAD_ARCHIVE }
    val records = rows.associateBy(ArchivedRow::key)
    val seen = mutableSetOf<Int>()
    for (item in stock) {
        require(seen.add(item.row)) { BAD_ARCHIVE }
        val record = requireNotNull(records[item.row]) { BAD_ARCHIVE }
        require(item.reorder == null || item.reorder in 0..MAX_STOCK_UNITS) { BAD_ARCHIVE }
        require(item.movements.isNotEmpty()) { BAD_ARCHIVE }
        limits.stockMoves(item.movements.size)
        var balance = 0L
        for ((index, movement) in item.movements.withIndex()) {
            require(movement.balance in 0..MAX_STOCK_UNITS &&
                movement.delta in -MAX_STOCK_UNITS..MAX_STOCK_UNITS &&
                movement.balance == balance + movement.delta) { BAD_ARCHIVE }
            require(if (movement.day == null) index == 0 else movement.day.year in 1..9999) { BAD_ARCHIVE }
            require(if (index == 0) movement.kind == StockKind.OPENING else when (movement.kind) {
                StockKind.OPENING -> false
                StockKind.RECEIVED -> movement.delta > 0
                StockKind.SOLD -> movement.delta < 0
                StockKind.COUNT -> movement.delta != 0L
            }) { BAD_ARCHIVE }
            balance = movement.balance
        }
        require(record.values.getValue(units) == "$balance.00") { BAD_ARCHIVE }
    }
}
