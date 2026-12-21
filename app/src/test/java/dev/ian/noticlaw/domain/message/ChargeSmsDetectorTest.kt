package dev.ian.noticlaw.domain.message

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

// All messages are synthetic; card numbers, amounts and dates are made up.
class ChargeSmsDetectorTest {

    @Test
    fun meituanBikeRenewalIsDetectedWithAmountAndMerchant() {
        val alert = ChargeSmsDetector.detect(
            "【美团】您的美团单车骑行卡已自动续费成功，扣款9.90元，有效期至2027-01-20。"
        )
        assertNotNull(alert)
        assertEquals(ChargeKind.AUTO_RENEWAL, alert!!.kind)
        assertEquals("9.90", alert.amount)
        assertEquals("美团单车", alert.merchant)
        assertEquals("自动续费 ¥9.90 · 美团单车", alert.headline())
    }

    @Test
    fun helloPasswordFreeDebitIsAutoDebit() {
        val alert = ChargeSmsDetector.detect("【哈啰】您购买的哈啰单车月卡已通过免密支付扣款15元。")
        assertEquals(ChargeKind.AUTO_DEBIT, alert?.kind)
        assertEquals("15.00", alert?.amount)
        assertEquals("哈啰单车", alert?.merchant)
    }

    @Test
    fun qingjuRideChargeUsesEarliestMerchantNotPaymentChannel() {
        val alert = ChargeSmsDetector.detect("【青桔】骑行结束，本次骑行费用1.5元已从微信支付扣除。")
        assertEquals(ChargeKind.DEDUCTION, alert?.kind)
        assertEquals("1.50", alert?.amount)
        assertEquals("青桔", alert?.merchant)
    }

    @Test
    fun bankDebitSkipsBalanceAndFindsMerchant() {
        val alert = ChargeSmsDetector.detect(
            "【示例银行】您尾号0000的储蓄卡12月20日10:20在哈啰出行消费人民币25.00元，余额1,234.56元。"
        )
        assertEquals(ChargeKind.DEDUCTION, alert?.kind)
        assertEquals("25.00", alert?.amount)
        assertEquals("哈啰出行", alert?.merchant)
    }

    @Test
    fun thousandsSeparatorAndCurrencySymbolAreNormalized() {
        val alert = ChargeSmsDetector.detect("【示例银行】您的信用卡自动扣款￥1,288.5，商户：示例健身房。")
        assertEquals("1288.50", alert?.amount)
        assertEquals("示例健身房", alert?.merchant)
    }

    @Test
    fun upcomingRenewalIsFlaggedBeforeMoneyLeaves() {
        val alert = ChargeSmsDetector.detect("【美团】您的骑行卡将于明日自动续费，届时将扣款9.9元。")
        assertEquals(ChargeKind.UPCOMING, alert?.kind)
        assertEquals("9.90", alert?.amount)
    }

    @Test
    fun failedDebitKeepsAmountDespiteBalanceWording() {
        val alert = ChargeSmsDetector.detect("【示例银行】自动扣款失败，余额不足，扣款金额30.00元。")
        assertEquals(ChargeKind.FAILED, alert?.kind)
        assertEquals("30.00", alert?.amount)
    }

    @Test
    fun strongKeywordMatchesWithoutAmount() {
        val alert = ChargeSmsDetector.detect("【示例视频】您的会员已开通连续包月，到期前将自动续费。")
        assertNotNull(alert)
        assertNull(alert!!.amount)
    }

    @Test
    fun weakKeywordWithoutAmountIsIgnored() {
        assertNull(ChargeSmsDetector.detect("【美团】您的骑行卡即将到期，记得续费哦"))
    }

    @Test
    fun refundsIncomeAndAdsAreExcluded() {
        assertNull(ChargeSmsDetector.detect("【美团】您的订单已退款9.90元，预计1-3个工作日到账"))
        assertNull(ChargeSmsDetector.detect("【示例银行】您尾号0000账户转入人民币500.00元"))
        assertNull(ChargeSmsDetector.detect("【哈啰】骑行卡限时立减，首月仅需1元！回T退订"))
        assertNull(ChargeSmsDetector.detect("【美团】您有一张消费券即将到期，满20元可用"))
    }

    @Test
    fun paymentVerificationCodeIsNotACharge() {
        assertNull(ChargeSmsDetector.detect("【示例银行】验证码123456，您正在支付25.00元，请勿泄露"))
    }

    @Test
    fun keywordRulesAreConfigurable() {
        val text = "【示例宽带】本月月租58元已从账户划走"
        assertNull(ChargeSmsDetector.detect(text))
        val custom = ChargeRules(keywords = listOf("月租"), merchants = emptyList())
        val alert = ChargeSmsDetector.detect(text, rules = custom)
        assertEquals("58.00", alert?.amount)
        assertEquals("示例宽带", alert?.merchant)
    }

    @Test
    fun customExcludeAndDisabledRulesSuppress() {
        val text = "【美团】美团单车骑行卡自动续费，扣款9.90元"
        assertNull(ChargeSmsDetector.detect(text, rules = ChargeRules(excludeKeywords = listOf("骑行卡"))))
        assertNull(ChargeSmsDetector.detect(text, rules = ChargeRules(enabled = false)))
    }

    @Test
    fun blankAndUnrelatedTextFailOpen() {
        assertNull(ChargeSmsDetector.detect(""))
        assertNull(ChargeSmsDetector.detect("今晚一起吃饭吗？"))
    }

    @Test
    fun senderNameIsLastResortMerchant() {
        val alert = ChargeSmsDetector.detect("您本月的服务费已自动扣款12元", sender = "示例云盘")
        assertEquals("示例云盘", alert?.merchant)
        val numeric = ChargeSmsDetector.detect("您本月的服务费已自动扣款12元", sender = "106900000000")
        assertNull(numeric?.merchant)
    }

    @Test
    fun parseListAcceptsChineseAndAsciiSeparators() {
        assertEquals(listOf("扣款", "续费", "代扣", "月租"), ChargeRules.parseList("扣款, 续费，代扣\n月租；扣款"))
    }
}
