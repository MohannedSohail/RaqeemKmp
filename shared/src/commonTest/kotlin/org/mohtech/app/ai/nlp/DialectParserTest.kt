package org.mohtech.app.ai.nlp

import org.mohtech.app.data.model.ExpenseCategory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DialectParserTest {

    private val parser = LocalDialectExpenseParser()
    private val fixedTimestamp = 1731168000000L

    // 1. Single item with Latin digits (Palestinian/Levantine)
    @Test
    fun testSingleItemWithLatinDigits() {
        val result = parser.parseSpokenText("بنزين ب 50 شيكل", defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        assertEquals(1, result.items.size)
        val item = result.items.first()
        assertEquals(50.0, item.amount)
        assertEquals("₪", item.currency)
        assertEquals(ExpenseCategory.TRANSPORT, item.category)
        assertTrue(item.payer.isCurrentUser)
    }

    // 2. Single item with Arabic number word
    @Test
    fun testSingleItemWithArabicWordAmount() {
        val result = parser.parseSpokenText("قهوة بعشرة شيكل", defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        assertEquals(1, result.items.size)
        val item = result.items.first()
        assertEquals(10.0, item.amount)
        assertEquals(ExpenseCategory.DINING, item.category)
    }

    // 3. Egyptian dialect with digits and Egyptian Pound
    @Test
    fun testEgyptianDialectWithDigits() {
        val result = parser.parseSpokenText("اشتريت دواء من الصيدلية ب 120 جنيه", defaultCurrency = "ج.م", currentTimestamp = fixedTimestamp)
        assertEquals(1, result.items.size)
        val item = result.items.first()
        assertEquals(120.0, item.amount)
        assertEquals("ج.م", item.currency)
        assertEquals(ExpenseCategory.HEALTH, item.category)
    }

    // 4. Egyptian dialect with compound word amount ("مية وخمسين")
    @Test
    fun testEgyptianCompoundWordAmount() {
        val result = parser.parseSpokenText("دفعت مية وخمسين جنيه في السوبرماركت", defaultCurrency = "ج.م", currentTimestamp = fixedTimestamp)
        val item = result.items.first()
        assertEquals(150.0, item.amount)
        assertEquals(ExpenseCategory.GROCERIES, item.category)
    }

    // 5. Gulf dialect with Arabic-Indic numerals (١٢٠ ريال)
    @Test
    fun testGulfDialectWithArabicIndicNumerals() {
        val result = parser.parseSpokenText("سوبرماركت ١٢٠ ريال حليب وبيض", defaultCurrency = "ر.س", currentTimestamp = fixedTimestamp)
        val item = result.items.first()
        assertEquals(120.0, item.amount)
        assertEquals("ر.س", item.currency)
        assertEquals(ExpenseCategory.GROCERIES, item.category)
    }

    // 6. Gulf dialect with word amount ("خمسمية ريال")
    @Test
    fun testGulfDialectWithWordAmount() {
        val result = parser.parseSpokenText("فاتورة الكهرباء خمسمية ريال", defaultCurrency = "ر.س", currentTimestamp = fixedTimestamp)
        val item = result.items.first()
        assertEquals(500.0, item.amount)
        assertEquals(ExpenseCategory.BILLS, item.category)
    }

    // 7. Fractional amount in item name ("نص كيلو جبنة ب 15 شيكل")
    @Test
    fun testFractionalQuantityItemName() {
        val result = parser.parseSpokenText("نص كيلو جبنة ب 15 شيكل", defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        val item = result.items.first()
        assertEquals(15.0, item.amount)
        assertEquals(ExpenseCategory.GROCERIES, item.category)
    }

    // 8. Shared expense split ("بيني وبين أحمد")
    @Test
    fun testSharedExpenseSplitBetweenTwo() {
        val result = parser.parseSpokenText("عشاء بستين شيكل بيني وبين أحمد", defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        val item = result.items.first()
        assertEquals(60.0, item.amount)
        assertEquals(ExpenseCategory.DINING, item.category)
        val split = item.split
        assertNotNull(split)
        assertEquals(30.0, split.amountPerPerson)
        assertEquals(2, split.participants.size)
    }

    // 9. Shared bill with explicit external payer ("دفعها محمد")
    @Test
    fun testSharedBillWithExplicitExternalPayer() {
        val result = parser.parseSpokenText("غداء ب 80 شيكل دفعها محمد", defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        val item = result.items.first()
        assertEquals(80.0, item.amount)
        assertEquals(ExpenseCategory.DINING, item.category)
        assertEquals("محمد", item.payer.name)
        assertTrue(!item.payer.isCurrentUser)
    }

    // 10. Explicit payer phrasing ("على حساب خالد")
    @Test
    fun testExplicitPayerOnAccountOf() {
        val result = parser.parseSpokenText("قهوة وحلا بثلاثين ريال على حساب خالد", defaultCurrency = "ر.س", currentTimestamp = fixedTimestamp)
        val item = result.items.first()
        assertEquals(30.0, item.amount)
        assertEquals("خالد", item.payer.name)
        assertTrue(!item.payer.isCurrentUser)
    }

    // 11. Large compound number word ("ألفين وميتين")
    @Test
    fun testLargeCompoundNumberWords() {
        val result = parser.parseSpokenText("إيجار البيت ألفين وميتين شيكل", defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        val item = result.items.first()
        assertEquals(2200.0, item.amount)
        assertEquals(ExpenseCategory.BILLS, item.category)
    }

    // 12. Multi-word item name
    @Test
    fun testMultiWordItemName() {
        val result = parser.parseSpokenText("تصليح كوشوك السيارة ب 70 شيكل", defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        val item = result.items.first()
        assertEquals(70.0, item.amount)
        assertEquals(ExpenseCategory.TRANSPORT, item.category)
    }

    // 13. Quarter fraction in name
    @Test
    fun testQuarterFractionInName() {
        val result = parser.parseSpokenText("ربع كيلو بن ب 25 شيكل", defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        val item = result.items.first()
        assertEquals(25.0, item.amount)
        assertEquals(ExpenseCategory.DINING, item.category)
    }

    // 14. Bank SMS - Bank of Palestine
    @Test
    fun testBankSmsBankOfPalestine() {
        val sms = "حركات بطاقة: تم شراء بمبلغ 150.00 ILS في سوبرماركت برافو"
        val proof = parser.parseBankSms(sms, fixedTimestamp)
        assertNotNull(proof)
        assertEquals(150.0, proof.extractedAmount)
        assertEquals("ILS", proof.currency)
        assertTrue(proof.merchant.contains("برافو"))
    }

    // 15. Bank SMS - Al Rajhi Bank (Saudi Arabia)
    @Test
    fun testBankSmsAlRajhi() {
        val sms = "شراء عبر مدى بمبلغ 85.50 SAR لدى صيدلية النهدي"
        val proof = parser.parseBankSms(sms, fixedTimestamp)
        assertNotNull(proof)
        assertEquals(85.50, proof.extractedAmount)
        assertEquals("SAR", proof.currency)
        assertTrue(proof.merchant.contains("النهدي"))
    }

    // 16. Fallback to GENERAL category
    @Test
    fun testGeneralFallbackCategory() {
        val result = parser.parseSpokenText("دفعت عشرين شيكل هدية", defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        val item = result.items.first()
        assertEquals(20.0, item.amount)
        assertEquals(ExpenseCategory.GENERAL, item.category)
    }

    // 17. Multiplied thousands: "ثلاثة آلاف شيكل"
    @Test
    fun testMultipliedThousandsArabicNumber() {
        val result = parser.parseSpokenText("إيجار ثلاثة آلاف شيكل", defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        val item = result.items.first()
        assertEquals(3000.0, item.amount)
        assertEquals(ExpenseCategory.BILLS, item.category)
    }

    // 18. Thousand and fraction: "ألف ونص شيكل"
    @Test
    fun testThousandAndHalfFraction() {
        val result = parser.parseSpokenText("قسط ألف ونص شيكل", defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        val item = result.items.first()
        assertEquals(1500.0, item.amount)
        assertEquals(ExpenseCategory.BILLS, item.category)
    }

    // 19. Hundred and quarter fraction: "مية وربع ريال"
    @Test
    fun testHundredAndQuarterFraction() {
        val result = parser.parseSpokenText("فاتورة مية وربع ريال", defaultCurrency = "ر.س", currentTimestamp = fixedTimestamp)
        val item = result.items.first()
        assertEquals(125.0, item.amount)
        assertEquals(ExpenseCategory.BILLS, item.category)
    }

    // 20. Explicit on-behalf: "سددت عن أحمد خمسين شيكل"
    @Test
    fun testPaidOnBehalfOfOther() {
        val result = parser.parseSpokenText("سددت عن أحمد خمسين شيكل غداء", defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        val item = result.items.first()
        assertEquals(50.0, item.amount)
        assertTrue(item.payer.isCurrentUser)
        assertNotNull(item.split)
        assertEquals("أحمد", item.split?.participants?.firstOrNull()?.name)
        assertEquals(50.0, item.split?.amountPerPerson)
    }

    // 21. Explicit paid for me: "دفع عني محمد ثمانين شيكل"
    @Test
    fun testPaidForMeByOther() {
        val result = parser.parseSpokenText("دفع عني محمد ثمانين شيكل عشاء", defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        val item = result.items.first()
        assertEquals(80.0, item.amount)
        assertEquals("محمد", item.payer.name)
        assertEquals(false, item.payer.isCurrentUser)
        assertNotNull(item.split)
        assertTrue(item.split?.participants?.firstOrNull()?.isCurrentUser == true)
    }

    // 22. Normalized contextual currency: "بنزين ب 50 شكل"
    @Test
    fun testNormalizedContextualCurrency() {
        val normalized = TranscriptNormalizer.normalize("بنزين ب 50 شكل")
        val result = parser.parseSpokenText(normalized.normalizedText, defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        val item = result.items.first()
        assertEquals(50.0, item.amount)
        assertEquals("₪", item.currency)
        assertEquals(ExpenseCategory.TRANSPORT, item.category)
    }

    // 23. Compound number with decimal fraction: "مية وخمسين ونص" -> 150.5
    @Test
    fun testCompoundNumberWithDecimalFraction() {
        val parsed = ArabicNumberNormalizer.parseArabicNumberWords("مية وخمسين ونص")
        assertEquals(150.5, parsed)
    }

    // 24. Units and tens with decimal fraction: "خمسة وثلاثين ونص" -> 35.5
    @Test
    fun testUnitsAndTensWithDecimalFraction() {
        val parsed = ArabicNumberNormalizer.parseArabicNumberWords("خمسة وثلاثين ونص")
        assertEquals(35.5, parsed)
    }

    // 25. ID uniqueness and valid prefix
    @Test
    fun testParseSpokenTextGeneratesUniqueIds() {
        val result1 = parser.parseSpokenText("قهوة بعشرة شيكل")
        val result2 = parser.parseSpokenText("قهوة بعشرة شيكل")
        assertEquals(1, result1.items.size)
        assertEquals(1, result2.items.size)
        val id1 = result1.items.first().id
        val id2 = result2.items.first().id
        assertTrue(id1.startsWith("exp_"), "Item ID must start with exp_")
        assertTrue(id2.startsWith("exp_"), "Item ID must start with exp_")
        assertTrue(id1 != id2, "Rapidly parsed items must have unique IDs")
    }

    // 26. Multi-item parsing: "دفعت 30 بنزين و15 قهوة و100 سوبرماركت"
    @Test
    fun testMultiItemAmountAnchoredParsing() {
        val result = parser.parseSpokenText(
            "دفعت 30 بنزين و15 قهوة و100 سوبرماركت",
            defaultCurrency = "₪",
            currentTimestamp = fixedTimestamp
        )
        assertEquals(3, result.items.size, "Batch must contain exactly 3 items")
        assertEquals(145.0, result.totalBatchAmount)

        val item1 = result.items[0]
        assertEquals(30.0, item1.amount)
        assertEquals("بنزين", item1.title)
        assertEquals(ExpenseCategory.TRANSPORT, item1.category)

        val item2 = result.items[1]
        assertEquals(15.0, item2.amount)
        assertEquals("قهوة", item2.title)
        assertEquals(ExpenseCategory.DINING, item2.category)

        val item3 = result.items[2]
        assertEquals(100.0, item3.amount)
        assertEquals("سوبرماركت", item3.title)
        assertEquals(ExpenseCategory.GROCERIES, item3.category)
    }

    // 27. Multi-party allocation: "مية شيكل ثلاثين إلي وأربعين للبيت وثلاثين لأخوي"
    @Test
    fun testMultiPartyAllocationExtraction() {
        val result = parser.parseSpokenText(
            "مية شيكل ثلاثين إلي وأربعين للبيت وثلاثين لأخوي",
            defaultCurrency = "₪",
            currentTimestamp = fixedTimestamp
        )
        assertEquals(1, result.items.size)
        val item = result.items.first()
        assertEquals(100.0, item.amount)
        assertEquals(30.0, item.myShare)

        val split = item.split
        assertNotNull(split)
        assertEquals(2, split.allocations.size)

        val allocHome = split.allocations.find { it.party.name == "البيت" }
        assertNotNull(allocHome)
        assertEquals(40.0, allocHome.amount)

        val allocBrother = split.allocations.find { it.party.name == "أخوي" }
        assertNotNull(allocBrother)
        assertEquals(30.0, allocBrother.amount)

        // Strict accounting identity: myShare + sum(allocations) == totalAmount
        val allocSum = split.allocations.sumOf { it.amount }
        assertEquals(100.0, (item.myShare ?: 0.0) + allocSum)
    }

    // 28. Remainder allocation: "مية شيكل نصيبي ثلاثين والباقي على محمد"
    @Test
    fun testRemainderAllocationExtraction() {
        val result = parser.parseSpokenText(
            "مية شيكل نصيبي ثلاثين والباقي على محمد",
            defaultCurrency = "₪",
            currentTimestamp = fixedTimestamp
        )
        assertEquals(1, result.items.size)
        val item = result.items.first()
        assertEquals(100.0, item.amount)
        assertEquals(30.0, item.myShare)

        val split = item.split
        assertNotNull(split)
        assertEquals(1, split.allocations.size)

        val allocMohammed = split.allocations.first()
        assertEquals("محمد", allocMohammed.party.name)
        assertEquals(70.0, allocMohammed.amount)
        assertEquals(100.0, (item.myShare ?: 0.0) + allocMohammed.amount)
    }

    // 29. Multi-item with "ب" notation: "بنزين ب 40 وقهوة ب 12"
    @Test
    fun testMultiItemWithPrepositionNotation() {
        val result = parser.parseSpokenText(
            "بنزين ب 40 وقهوة ب 12",
            defaultCurrency = "₪",
            currentTimestamp = fixedTimestamp
        )
        assertEquals(2, result.items.size)
        assertEquals(52.0, result.totalBatchAmount)

        assertEquals(40.0, result.items[0].amount)
        assertEquals(ExpenseCategory.TRANSPORT, result.items[0].category)

        assertEquals(12.0, result.items[1].amount)
        assertEquals(ExpenseCategory.DINING, result.items[1].category)
    }

    // 30. Quantity rejection with digit: "2 كيلو تفاح ب 20 شيكل"
    @Test
    fun testQuantityRejectionWithDigit() {
        val result = parser.parseSpokenText(
            "2 كيلو تفاح ب 20 شيكل",
            defaultCurrency = "₪",
            currentTimestamp = fixedTimestamp
        )
        val item = result.items.first()
        assertEquals(20.0, item.amount)
        assertEquals(ExpenseCategory.GROCERIES, item.category)
        assertTrue(item.title.contains("تفاح"), "Dynamic title must retain item name 'تفاح'")
    }

    // 31. Dynamic Title Extraction for novel item/merchant
    @Test
    fun testDynamicTitleExtractionForNovelItem() {
        val result = parser.parseSpokenText(
            "اشتريت كتب ب 50 شيكل",
            defaultCurrency = "₪",
            currentTimestamp = fixedTimestamp
        )
        val item = result.items.first()
        assertEquals(50.0, item.amount)
        assertEquals("كتب", item.title, "Title should be dynamically derived as 'كتب'")
    }

    // 32. Multi-item phrase with word amounts
    @Test
    fun testMultiItemPhraseWithWordAmounts() {
        val result = parser.parseSpokenText(
            "بنزين بأربعين وقهوة باثني عشر",
            defaultCurrency = "₪",
            currentTimestamp = fixedTimestamp
        )
        assertEquals(2, result.items.size)
        assertEquals(52.0, result.totalBatchAmount)
        assertEquals(40.0, result.items[0].amount)
        assertEquals(ExpenseCategory.TRANSPORT, result.items[0].category)
        assertEquals(12.0, result.items[1].amount)
        assertEquals("قهوة", result.items[1].title)
        assertEquals(ExpenseCategory.DINING, result.items[1].category)
    }

    // 33. Multi-item with Arabic word amounts where tens precede hundreds ("بخمسين ومية")
    @Test
    fun testMultiItemTensBeforeHundredsDoesNotMergeNumbers() {
        val result = parser.parseSpokenText(
            "بنزين بخمسين وقهوة بعشرين ومية سوبرماركت",
            defaultCurrency = "₪",
            currentTimestamp = fixedTimestamp
        )
        assertEquals(3, result.items.size)
        assertEquals(170.0, result.totalBatchAmount)
        assertEquals(50.0, result.items[0].amount)
        assertEquals(ExpenseCategory.TRANSPORT, result.items[0].category)
        assertEquals(20.0, result.items[1].amount)
        assertEquals("قهوة", result.items[1].title)
        assertEquals(ExpenseCategory.DINING, result.items[1].category)
        assertEquals(100.0, result.items[2].amount)
        assertEquals("سوبرماركت", result.items[2].title)
        assertEquals(ExpenseCategory.GROCERIES, result.items[2].category)
    }

    // 34. Multi-item preserving valid compound numbers ("بمية وخمسين وتكسي بعشرين")
    @Test
    fun testMultiItemPreservesValidCompoundNumbers() {
        val result = parser.parseSpokenText(
            "بنزين بمية وخمسين وتكسي بعشرين",
            defaultCurrency = "₪",
            currentTimestamp = fixedTimestamp
        )
        assertEquals(2, result.items.size)
        assertEquals(170.0, result.totalBatchAmount)
        assertEquals(150.0, result.items[0].amount)
        assertEquals(ExpenseCategory.TRANSPORT, result.items[0].category)
        assertEquals(20.0, result.items[1].amount)
        assertEquals("تكسي", result.items[1].title)
        assertEquals(ExpenseCategory.TRANSPORT, result.items[1].category)
    }

    // 35. Multi-item separated by Arabic commas
    @Test
    fun testMultiItemCommaSeparated() {
        val result = parser.parseSpokenText(
            "بنزين 50، قهوة 15، سوبرماركت 100",
            defaultCurrency = "₪",
            currentTimestamp = fixedTimestamp
        )
        assertEquals(3, result.items.size)
        assertEquals(165.0, result.totalBatchAmount)
        assertEquals(50.0, result.items[0].amount)
        assertEquals(15.0, result.items[1].amount)
        assertEquals(100.0, result.items[2].amount)
    }

    // 36. Dual currency amounts ("شيكلين", "ريالين")
    @Test
    fun testDualCurrencyColloquialAmounts() {
        val r1 = parser.parseSpokenText("قهوة بشيكلين", defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        assertEquals(2.0, r1.items.first().amount)
        assertEquals("₪", r1.items.first().currency)

        val r2 = parser.parseSpokenText("عصير بريالين", defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        assertEquals(2.0, r2.items.first().amount)
        assertEquals("ر.س", r2.items.first().currency)
    }

    // 37. Construct hundreds and colloquial teens
    @Test
    fun testConstructHundredsAndColloquialTeens() {
        val r1 = parser.parseSpokenText("فاتورة خمسميت ريال", defaultCurrency = "ر.س", currentTimestamp = fixedTimestamp)
        assertEquals(500.0, r1.items.first().amount)
        assertEquals(ExpenseCategory.BILLS, r1.items.first().category)

        val r2 = parser.parseSpokenText("شاورما بخمستعش شيكل", defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        assertEquals(15.0, r2.items.first().amount)
        assertEquals(ExpenseCategory.DINING, r2.items.first().category)
    }

    // 38. Expanded dialect categories and non-party "ليرة" currency guard
    @Test
    fun testExpandedCategoriesAndCurrencyGuard() {
        val r1 = parser.parseSpokenText("شحن رصيد نت ب 50 شيكل", defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        assertEquals(ExpenseCategory.BILLS, r1.items.first().category)
        assertEquals("شحن رصيد", r1.items.first().title)

        val r2 = parser.parseSpokenText("قهوة ب 30 ليرة", defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        assertEquals(30.0, r2.items.first().amount)
        assertEquals(null, r2.items.first().split, "Currency word 'ليرة' must not create a false party allocation")
    }

    // 39. Levantine Whisper phonetic currency variants: شيكل / شيك / شكل
    @Test
    fun testLevantineShekelVariants() {
        val inputs = listOf(
            "بنزين ب 50 شيكل" to 50.0,
            "قهوة ب 10 شيك" to 10.0,
            "شاورما ب 25 شكل" to 25.0
        )
        for ((text, expectedAmount) in inputs) {
            val cleaned = ArabicSpeechPostProcessor.clean(text)
            val normalized = TranscriptNormalizer.normalize(cleaned)
            val result = parser.parseSpokenText(normalized.normalizedText, defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
            assertEquals(1, result.items.size, "Expected 1 item for '$text'")
            assertEquals(expectedAmount, result.items.first().amount, "Amount mismatch for '$text'")
            assertEquals("₪", result.items.first().currency, "Currency must resolve to ₪ for '$text'")
        }
    }

    // 40. Jordanian دينار & ليرة currency handling
    @Test
    fun testJordanianDinarAndLira() {
        val r1 = parser.parseSpokenText("تكسي بعشرة دينار", defaultCurrency = "د.أ", currentTimestamp = fixedTimestamp)
        assertEquals(10.0, r1.items.first().amount)
        assertEquals("د.أ", r1.items.first().currency)
        assertEquals(ExpenseCategory.TRANSPORT, r1.items.first().category)

        val r2 = parser.parseSpokenText("غداء ب 15 ليرة", defaultCurrency = "د.أ", currentTimestamp = fixedTimestamp)
        assertEquals(15.0, r2.items.first().amount)
        assertEquals("د.أ", r2.items.first().currency)
        assertEquals(ExpenseCategory.DINING, r2.items.first().category)
        assertEquals(null, r2.items.first().split)
    }

    // 41. Levantine/Jordanian fractional coin: بريزة (0.10)
    @Test
    fun testLevantineBareezaFraction() {
        val r1 = parser.parseSpokenText("علكة ببريزة", defaultCurrency = "د.أ", currentTimestamp = fixedTimestamp)
        assertEquals(0.1, r1.items.first().amount, 0.001)

        val r2 = parser.parseSpokenText("قهوة بدينار وبريزة", defaultCurrency = "د.أ", currentTimestamp = fixedTimestamp)
        assertEquals(1.1, r2.items.first().amount, 0.001)
        assertEquals("د.أ", r2.items.first().currency)
    }

    // 42. خمسين (50) vs خمسة (5) distinction
    @Test
    fun testKhamsinVsKhamsaDistinction() {
        val rFive = parser.parseSpokenText("قهوة بخمسة شيكل", defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        assertEquals(5.0, rFive.items.first().amount)

        val rFifty = parser.parseSpokenText("بنزين بخمسين شيكل", defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        assertEquals(50.0, rFifty.items.first().amount)
    }

    // 43. Levantine/Jordanian shared split with "بيني وبين"
    @Test
    fun testLevantineSharedSplitBetweenUs() {
        val result = parser.parseSpokenText("فطور بعشرين دينار بيني وبين رامي", defaultCurrency = "د.أ", currentTimestamp = fixedTimestamp)
        val item = result.items.first()
        assertEquals(20.0, item.amount)
        assertEquals("د.أ", item.currency)
        assertEquals(ExpenseCategory.DINING, item.category)
        val split = item.split
        assertNotNull(split)
        assertEquals(10.0, split.amountPerPerson)
        assertEquals(2, split.participants.size)
        assertTrue(split.participants.any { it.name == "رامي" })
    }

    // 44. FastConformer real-world multi-person split ("عشرين على محمد و عشرة على أحمد" & "عشرين لمحمد و ثلاثين لمحسن و خمسين للبيت")
    @Test
    fun testMultiPersonSplitWithTotalAndAlaOrLam() {
        val raw1 = "اشتريت أغراض ب ثلاثلاثون شاكل عشرين على محمد و عشرة على أحمد"
        val cleaned1 = ArabicSpeechPostProcessor.clean(raw1)
        val r1 = parser.parseSpokenText(cleaned1, defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        assertEquals(1, r1.items.size, "Must parse as 1 total expense, not separate items")
        val item1 = r1.items.first()
        assertEquals(30.0, item1.amount)
        assertEquals(0.0, item1.myShare)
        val split1 = item1.split
        assertNotNull(split1)
        assertEquals(2, split1.allocations.size)
        assertEquals(20.0, split1.allocations.first { it.party.name == "محمد" }.amount)
        assertEquals(10.0, split1.allocations.first { it.party.name == "أحمد" }.amount)

        val raw2 = "اشتريت بمية اكل عشرين شاكل لمحمد و ثلاثين لمحسن و خمسين للبيت"
        val cleaned2 = ArabicSpeechPostProcessor.clean(raw2)
        val r2 = parser.parseSpokenText(cleaned2, defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        assertEquals(1, r2.items.size, "Must parse as 1 total expense with 3 allocations")
        val item2 = r2.items.first()
        assertEquals(100.0, item2.amount)
        assertEquals(0.0, item2.myShare)
        val split2 = item2.split
        assertNotNull(split2)
        assertEquals(3, split2.allocations.size)
        assertEquals(20.0, split2.allocations.first { it.party.name == "محمد" }.amount)
        assertEquals(30.0, split2.allocations.first { it.party.name == "محسن" }.amount)
        assertEquals(50.0, split2.allocations.first { it.party.name == "البيت" }.amount)
    }

    // 45. FastConformer separated hundreds ("خمس مية" -> 500) and "بئتان وخمسين" -> 250
    @Test
    fun testFastConformerSeparatedHundredsAndTwoFifty() {
        val c1 = ArabicSpeechPostProcessor.clean("اشتريت ب خمس مية يكل أغراض للبيت")
        val r1 = parser.parseSpokenText(c1, defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        assertEquals(500.0, r1.items.first().amount)
        assertEquals("₪", r1.items.first().currency)

        val c2 = ArabicSpeechPostProcessor.clean("اشتريت بخمس مية شيكل أغراض للبيت")
        val r2 = parser.parseSpokenText(c2, defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        assertEquals(500.0, r2.items.first().amount)

        val c3 = ArabicSpeechPostProcessor.clean("اشتريت بئتان وخمسين يكلة أغراض للبيت")
        val r3 = parser.parseSpokenText(c3, defaultCurrency = "₪", currentTimestamp = fixedTimestamp)
        assertEquals(250.0, r3.items.first().amount)
        assertEquals("₪", r3.items.first().currency)
    }
}
