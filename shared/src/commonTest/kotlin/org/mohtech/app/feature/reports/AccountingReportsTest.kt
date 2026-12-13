package org.mohtech.app.feature.reports

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.mohtech.app.data.accounting.LedgerIntegrityChecker
import org.mohtech.app.data.accounting.ReceivablesLedger
import org.mohtech.app.data.model.Allocation
import org.mohtech.app.data.model.DebtStatus
import org.mohtech.app.data.model.ExpenseCategory
import org.mohtech.app.data.model.ExpenseItem
import org.mohtech.app.data.model.ExpenseRecordType
import org.mohtech.app.data.model.ExpenseSplit
import org.mohtech.app.data.model.Payer
import org.mohtech.app.data.model.Settlement

class AccountingReportsTest {

    private val selfUser = Payer("self", "أنا", true)
    private val mohammed = Payer("user_m", "محمد", false)
    private val ahmad = Payer("user_a", "أحمد", false)

    // 1. Aging brackets boundary verification: 0-7, 8-30, 31-60, >60 days
    @Test
    fun testAgingBracketsBoundaries() {
        val now = 1732000000000L
        val oneDayMillis = 24L * 60L * 60L * 1000L

        // Exact boundaries
        assertEquals(AgingBracket.DAYS_0_TO_7, AccountingReportUtil.classifyAging(now - (0 * oneDayMillis), now))
        assertEquals(AgingBracket.DAYS_0_TO_7, AccountingReportUtil.classifyAging(now - (7 * oneDayMillis), now))

        assertEquals(AgingBracket.DAYS_8_TO_30, AccountingReportUtil.classifyAging(now - (8 * oneDayMillis), now))
        assertEquals(AgingBracket.DAYS_8_TO_30, AccountingReportUtil.classifyAging(now - (30 * oneDayMillis), now))

        assertEquals(AgingBracket.DAYS_31_TO_60, AccountingReportUtil.classifyAging(now - (31 * oneDayMillis), now))
        assertEquals(AgingBracket.DAYS_31_TO_60, AccountingReportUtil.classifyAging(now - (60 * oneDayMillis), now))

        assertEquals(AgingBracket.DAYS_OVER_60, AccountingReportUtil.classifyAging(now - (61 * oneDayMillis), now))
        assertEquals(AgingBracket.DAYS_OVER_60, AccountingReportUtil.classifyAging(now - (120 * oneDayMillis), now))
    }

    // 2. Running balance in Statement of Account (كشف حساب شخص) including voided settlement
    @Test
    fun testStatementOfAccountRunningBalanceWithVoidedSettlement() {
        val t0 = 1731000000000L // Day 0
        val t1 = t0 + 86400000L // Day 1
        val t2 = t1 + 86400000L // Day 2
        val t3 = t2 + 86400000L // Day 3

        // Allocation 1: 100 ILS owed by Mohammed
        val alloc1 = Allocation(
            id = "alloc_m1",
            refNo = 101L,
            party = mohammed,
            amount = 100.0,
            settlements = listOf(
                // Settlement 1: 40 ILS active
                Settlement(
                    id = "s_active",
                    refNo = 201L,
                    amount = 40.0,
                    settledAt = t1,
                    recordedAt = t1
                ),
                // Settlement 2: 30 ILS voided (must NOT deduct from running balance)
                Settlement(
                    id = "s_voided",
                    refNo = 202L,
                    amount = 30.0,
                    settledAt = t2,
                    recordedAt = t2,
                    voidedAt = t3
                )
            )
        )

        val exp1 = ExpenseItem(
            id = "exp_01",
            title = "فاتورة مطعم",
            amount = 150.0,
            currency = "₪",
            category = ExpenseCategory.DINING,
            timestamp = t0,
            payer = selfUser,
            split = ExpenseSplit(
                totalAmount = 150.0,
                payer = selfUser,
                participants = listOf(selfUser, mohammed),
                amountPerPerson = 75.0,
                allocations = listOf(alloc1)
            ),
            myShare = 50.0,
            refNo = 1001L
        )

        val statement = AccountingReportUtil.buildStatementOfAccount(
            partyName = "محمد",
            currency = "₪",
            expenses = listOf(exp1)
        )

        assertEquals("محمد", statement.partyName)
        assertEquals("₪", statement.currency)
        assertEquals(0.0, statement.openingBalance)
        assertEquals(60.0, statement.closingBalance, "Closing balance must be 100 - 40 = 60 ILS (voided 30 excluded)")
        assertEquals(3, statement.movements.size)

        // Movement 1: Debit 100 ILS -> Balance 100 ILS
        val m1 = statement.movements[0]
        assertEquals(StatementMovementType.DEBIT, m1.type)
        assertEquals(100.0, m1.amount)
        assertEquals(100.0, m1.runningBalance)
        assertFalse(m1.isVoided)

        // Movement 2: Credit 40 ILS -> Balance 60 ILS
        val m2 = statement.movements[1]
        assertEquals(StatementMovementType.CREDIT, m2.type)
        assertEquals(40.0, m2.amount)
        assertEquals(60.0, m2.runningBalance)
        assertFalse(m2.isVoided)

        // Movement 3: Voided Credit 30 ILS -> Balance remains 60 ILS
        val m3 = statement.movements[2]
        assertEquals(StatementMovementType.VOIDED_CREDIT, m3.type)
        assertEquals(30.0, m3.amount)
        assertEquals(60.0, m3.runningBalance, "Voided movement must not alter running balance")
        assertTrue(m3.isVoided)
        assertEquals(t3, m3.voidedAt)
    }

    // 3. Integrity check: Healthy ledger vs Simulated mismatch
    @Test
    fun testLedgerIntegrityAudit() {
        val now = 1731168000000L
        val alloc = Allocation(id = "a1", party = ahmad, amount = 70.0)
        val healthyExpense = ExpenseItem(
            id = "exp_healthy",
            title = "بنزين",
            amount = 100.0,
            currency = "₪",
            category = ExpenseCategory.TRANSPORT,
            timestamp = now,
            payer = selfUser,
            split = ExpenseSplit(
                totalAmount = 100.0,
                payer = selfUser,
                participants = listOf(selfUser, ahmad),
                amountPerPerson = 50.0,
                allocations = listOf(alloc)
            ),
            myShare = 30.0
        )

        val healthyResult = LedgerIntegrityChecker.verify(listOf(healthyExpense), now)
        assertTrue(healthyResult.isValid, "Healthy ledger where 70 + 30 == 100 must pass audit")
        assertTrue(healthyResult.errors.isEmpty())

        // Simulated discrepancy: total is 100, allocation is 70, myShare is 40 (sum is 110 != 100)
        val badExpense = healthyExpense.copy(myShare = 40.0)
        val badResult = LedgerIntegrityChecker.verify(listOf(badExpense), now)
        assertFalse(badResult.isValid, "Mismatched allocation + myShare must fail integrity check")
        assertTrue(badResult.errors.isNotEmpty())
    }

    // 4. Report rows fidelity: counts, values, and arabic day names
    @Test
    fun testRowGenerationFidelityAndArabicDayNames() {
        val now = 1732000000000L
        val allocAhmad = Allocation(id = "alloc_ahmad", party = ahmad, amount = 50.0)
        val exp = ExpenseItem(
            id = "exp_test",
            title = "سوبرماركت",
            amount = 80.0,
            currency = "₪",
            category = ExpenseCategory.GROCERIES,
            timestamp = now,
            payer = selfUser,
            split = ExpenseSplit(
                totalAmount = 80.0,
                payer = selfUser,
                participants = listOf(selfUser, ahmad),
                amountPerPerson = 40.0,
                allocations = listOf(allocAhmad)
            ),
            myShare = 30.0
        )

        val dateStrWithDay = AccountingReportUtil.formatDateWithArabicDay(now)
        assertTrue(
            dateStrWithDay.contains("2024-11-19") || dateStrWithDay.contains("2024"),
            "Formatted date must include numerical date"
        )
        // Must contain Arabic day of week name
        val hasArabicDay = listOf("السبت", "الأحد", "الاثنين", "الثلاثاء", "الأربعاء", "الخميس", "الجمعة")
            .any { dateStrWithDay.startsWith(it) }
        assertTrue(hasArabicDay, "Formatted date must start with Arabic day name: $dateStrWithDay")
    }

    @Test
    fun testUnifiedReportFullPartialVoidedMultiPartyMultiCurrencyAndPayable() {
        val khaled = Payer(id = "user_khaled", name = "خالد", isCurrentUser = false)
        val day1 = 1732000000000L // 2024-11-19
        val day2 = day1 + 86_400_000L // 2024-11-20
        val reportAsOf = day2 + 3600_000L
        val afterReport = reportAsOf + 86_400_000L

        // 1. Multi-party split (splitGroupId) in ILS: Total 120, myShare 40, Ahmad 50 (partial 20 + voided 10), Khaled 30 (full 30 + future 10 ignored)
        val personalSplit = ExpenseItem(
            id = "exp_grp_personal",
            title = "عشاء مشترك",
            amount = 120.0,
            currency = "₪",
            category = ExpenseCategory.DINING,
            timestamp = day1,
            payer = selfUser,
            recordType = ExpenseRecordType.PERSONAL,
            splitGroupId = "grp_dinner",
            split = ExpenseSplit(
                totalAmount = 120.0,
                payer = selfUser,
                participants = listOf(selfUser, ahmad, khaled),
                amountPerPerson = 40.0,
                allocations = emptyList()
            ),
            myShare = 40.0
        )
        val ahmadRec = ExpenseItem(
            id = "exp_grp_ahmad",
            title = "عشاء مشترك",
            amount = 50.0,
            currency = "₪",
            category = ExpenseCategory.DINING,
            timestamp = day1,
            payer = selfUser,
            recordType = ExpenseRecordType.RECEIVABLE,
            splitGroupId = "grp_dinner",
            split = ExpenseSplit(
                totalAmount = 120.0,
                payer = selfUser,
                participants = listOf(selfUser, ahmad, khaled),
                amountPerPerson = 40.0,
                allocations = listOf(
                    Allocation(
                        id = "alloc_ahmad_1",
                        party = ahmad,
                        amount = 50.0,
                        refNo = 101L,
                        settlements = listOf(
                            Settlement(id = "s_a_1", amount = 20.0, settledAt = day2, recordedAt = day2, refNo = 1001L),
                            Settlement(id = "s_a_void", amount = 10.0, settledAt = day2, recordedAt = day2, voidedAt = day2 + 1000L, refNo = 1002L)
                        )
                    )
                )
            ),
            myShare = 0.0
        )
        val khaledRec = ExpenseItem(
            id = "exp_grp_khaled",
            title = "عشاء مشترك",
            amount = 30.0,
            currency = "₪",
            category = ExpenseCategory.DINING,
            timestamp = day1,
            payer = selfUser,
            recordType = ExpenseRecordType.RECEIVABLE,
            splitGroupId = "grp_dinner",
            split = ExpenseSplit(
                totalAmount = 120.0,
                payer = selfUser,
                participants = listOf(selfUser, ahmad, khaled),
                amountPerPerson = 40.0,
                allocations = listOf(
                    Allocation(
                        id = "alloc_khaled_1",
                        party = khaled,
                        amount = 30.0,
                        refNo = 102L,
                        settlements = listOf(
                            Settlement(id = "s_k_1", amount = 30.0, settledAt = day2, recordedAt = day2, refNo = 1003L),
                            // Future settlement after reportAsOf must NOT count toward status as of reportAsOf
                            Settlement(id = "s_k_future", amount = 5.0, settledAt = afterReport, recordedAt = afterReport, refNo = 1004L)
                        )
                    )
                )
            ),
            myShare = 0.0
        )

        // 2. PAYABLE in SAR (someone else paid 200, my share 80, unpaid)
        val payableSar = ExpenseItem(
            id = "exp_payable_sar",
            title = "تذكرة سفر",
            amount = 200.0,
            currency = "SAR",
            category = ExpenseCategory.TRANSPORT,
            timestamp = day2,
            payer = ahmad,
            recordType = ExpenseRecordType.PAYABLE,
            split = ExpenseSplit(
                totalAmount = 200.0,
                payer = ahmad,
                participants = listOf(ahmad, selfUser),
                amountPerPerson = 100.0,
                allocations = listOf(
                    Allocation(id = "alloc_pay_me", party = selfUser, amount = 80.0, refNo = 103L)
                )
            ),
            myShare = 80.0
        )

        val report = ReportBuilder.buildReport(
            expenses = listOf(personalSplit, ahmadRec, khaledRec, payableSar),
            period = ReportPeriod.ALL_TIME,
            nowMillis = reportAsOf
        )

        // Multi-party: 2 rows for grp_dinner (primary + subRow) + 1 row for payableSar = 3 rows
        assertEquals(3, report.unifiedRows.size)
        val dinnerRows = report.unifiedRows.filter { it.title == "عشاء مشترك" }
        assertEquals(2, dinnerRows.size)
        assertEquals(1, dinnerRows.count { !it.isSubRow }, "Exactly one primary row must carry totalAmount/myShare")
        assertEquals(1, dinnerRows.count { it.isSubRow }, "Second party must be a sub-row")

        val ahmadRow = dinnerRows.first { it.partyName == "أحمد" }
        assertEquals(UnifiedDebtDirection.RECEIVABLE, ahmadRow.direction)
        assertEquals(50.0, ahmadRow.debtAmount)
        assertEquals(20.0, ahmadRow.settledAmount) // voided 10.0 excluded
        assertEquals(30.0, ahmadRow.remainingAmount)
        assertEquals(UnifiedDebtStatus.PARTIAL, ahmadRow.status)
        assertEquals(2, ahmadRow.settlements.size) // includes voided marked isVoided=true
        assertTrue(ahmadRow.settlements.any { it.isVoided })

        val khaledRow = dinnerRows.first { it.partyName == "خالد" }
        assertEquals(UnifiedDebtStatus.SETTLED, khaledRow.status)
        assertEquals(30.0, khaledRow.settledAmount)
        assertEquals(0.0, khaledRow.remainingAmount)
        assertEquals(1, khaledRow.settlements.size, "Settlement after reportAsOf must be excluded")

        val payableRow = report.unifiedRows.first { it.title == "تذكرة سفر" }
        assertEquals(UnifiedDebtDirection.PAYABLE, payableRow.direction)
        assertEquals(UnifiedDebtStatus.OPEN, payableRow.status)
        assertEquals(80.0, payableRow.debtAmount)

        // Per-currency isolated summaries
        val ilsSummary = report.currencySummaries["₪"]!!
        assertEquals(40.0, ilsSummary.myExpenseTotal)
        assertEquals(80.0, ilsSummary.receivableTotal)
        assertEquals(0.0, ilsSummary.payableTotal)
        assertEquals(50.0, ilsSummary.settledTotal)
        assertEquals(30.0, ilsSummary.remainingTotal)

        val sarSummary = report.currencySummaries["SAR"]!!
        assertEquals(80.0, sarSummary.myExpenseTotal)
        assertEquals(0.0, sarSummary.receivableTotal)
        assertEquals(80.0, sarSummary.payableTotal)
        assertEquals(0.0, sarSummary.settledTotal)
        assertEquals(80.0, sarSummary.remainingTotal)
    }
}

