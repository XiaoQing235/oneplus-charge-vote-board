package dev.chargeboard

import dev.chargeboard.gateway.*
import dev.chargeboard.rules.*
import org.junit.Assert.*
import org.junit.Test

class RuleArbitrationTest {
    private val baseline = TelemetrySnapshot(usbOnline = true, capacity = 50, protocolType = "6", fastChargeClass = 4,
        shellTempMilliC = 41500, adapterPower = "65000", mmiEnable = true,
        groups = mapOf("UFCS_CURR" to VotableInfo("UFCS_CURR", forceActive = true, forceVal = 3200)))
    private val low = RuleItem("low","基础",true, ConditionType.SOC_RANGE, actionType = ActionType.FORCE_GROUP, targetValue = "2500")
    private val high = low.copy(id = "high", name = "优先", conditionType = ConditionType.SCREEN_STATE,
        priority = 9, targetValue = "1800")
    private fun run(rules: List<RuleItem>, prior: EvalResult? = null, lit: Boolean = true,
                    signals: RuleSignals = RuleSignals(), plug: Boolean = true, snap: TelemetrySnapshot = baseline) =
        RuleEngine.evaluate(rules, snap, prior?.nextLeases.orEmpty(), true, plug, false, lit, 12, signals, prior?.runtime.orEmpty())

    @Test fun higherPriorityHandsBackWithoutReleasingTheGroup() {
        val rules = listOf(low,high)
        val first = run(rules,lit=false)
        assertEquals("2500", first.commands.single().payload.getString("value"))
        val second = run(rules,first)
        assertEquals(setOf("high"), second.activeRuleIds)
        assertEquals("1800",second.commands.single().payload.getString("value"))
        assertEquals(1,second.conflicts.size)
        assertTrue(run(rules,second).commands.isEmpty())
        val third = run(rules,second,lit=false)
        assertEquals("2500",third.commands.single().payload.getString("value"))
        val end = run(emptyList(),third)
        assertEquals("3200",end.commands.single().payload.getString("value"))
        assertTrue(end.nextLeases.isEmpty())
        assertEquals(1, possibleConflicts(rules).size)
    }

    @Test fun conjunctsDelaysAndIndependentActions() {
        val rule = high.copy(moreConditions = listOf(ConditionType.FOREGROUND,ConditionType.ADAPTER,ConditionType.SOC_RANGE),
            moreActions = listOf(ActionType.RECORD,ActionType.OVERLAY, ActionType.MMI_PAUSE),
            foreground = "com.example.app", minAdapterW = 65, enterSeconds = 5, leaveSeconds = 10)
        assertEquals(rule,RuleItem.decodeList(RuleItem.encodeList(listOf(rule))).single())
        val r = listOf(rule)
        val start = run(r, signals=RuleSignals(0,"com.example.app"))
        assertTrue(start.commands.isEmpty())
        val hit = run(r,start,signals=RuleSignals(5000,"com.example.app"))
        assertEquals(2,hit.nextLeases.size)
        assertEquals(2,hit.batchOps().size)
        assertTrue(hit.recording && hit.overlay)
        val holding = run(r,hit,signals=RuleSignals(6000))
        assertTrue(holding.recording)
        val end = run(r,holding,signals=RuleSignals(16000))
        assertEquals(2,end.batchOps().size)
        assertFalse(end.recording)
        assertEquals(2,run(r,holding,plug=false).commands.size)
        assertTrue(run(listOf(rule.copy(anyCondition=true,enterSeconds=0))).recording)
    }

    @Test fun bypassPreservesSeparatePlcVoteAndSetting() {
        val s = baseline.copy(settings = mapOf("bypass_charge_state" to "1"),
            groups = mapOf("PLC_FORCE_BUCK" to VotableInfo("PLC_FORCE_BUCK", status = "PLC_FORCE_BUCK: USER_VOTER: en=0 v=0")))
        val lease = run(listOf(low.copy(actionType=ActionType.BYPASS_CHARGE)), snap = s)
        val ops = run(emptyList(),lease).batchOps()
        assertEquals("1",ops[0].getString("value"))
        assertEquals("0",ops[1].getString("value"))
    }

    @Test fun failedHandoffRetainsOnlyUnrestoredOrStillOwnedTargets() {
        val prior = run(listOf(low.copy(moreActions = listOf(ActionType.MMI_PAUSE))))
        prior.checkBaselines(emptyMap(),baseline)
        assertTrue(runCatching { prior.checkBaselines(emptyMap(),baseline.copy(groups=emptyMap())) }.isFailure)
        val handoff = run(listOf(high),prior)
        val attempted = mutableListOf<String>()
        val retained = handoff.recoverExpired(prior.nextLeases) { attempted += it.single().getString("key") }
        assertEquals(listOf(CHG_BASE + "battery/mmi_charging_enable"),attempted)
        assertEquals("UFCS_CURR",retained.values.single().targetKey)
        val fail = run(emptyList(),prior).recoverExpired(prior.nextLeases) { error("offline") }
        assertEquals(prior.nextLeases,fail)
    }

    @Test fun sameTargetAliasesAndEditsDoNotRestoreMidHandoff() {
        val a = low.copy(actionType=ActionType.MMI_PAUSE)
        val b = high.copy(actionType=ActionType.WRITE_NODE, nodeKey=CHG_BASE+"battery/mmi_charging_enable",
            nodeActiveVal="1",nodeRestoreVal="0")
        assertEquals(1,possibleConflicts(listOf(a,b)).size)
        val hit = run(listOf(a))
        val handoff = run(listOf(a,b),hit)
        assertEquals(1,handoff.commands.size)
        assertEquals("1",handoff.nextLeases.values.single().initialValue)
        val edit = run(listOf(b.copy(nodeActiveVal="0")),handoff)
        assertEquals("0",edit.commands.single().payload.getString("value"))
        assertEquals("1",run(emptyList(),edit).commands.single().payload.getString("value"))
    }

    @Test fun trendUsesElapsedTimeAndDropsStaleIntervals() {
        val inputs = RuleInputs()
        val s = baseline.copy(batteryVoltageUv = 4000000,batteryCurrentMa = -10000)
        val app = resumedPackage("topResumedActivity=ActivityRecord{abcd u0 com.example.game/.Main t12}")
        assertEquals("com.example.game",app)
        assertNull(inputs.sample(0,s,app).risePerMinute)
        val trend = inputs.sample(12000,s.copy(shellTempMilliC = 42500,batteryCurrentMa = -5000),app)
        assertEquals(5.0,trend.risePerMinute!!,0.001)
        assertEquals(-20.0,trend.netChangeW!!,0.001)
        val rule = low.copy(conditionType=ConditionType.TEMP_RISE,moreConditions=listOf(ConditionType.POWER_CHANGE))
        assertEquals(1,run(listOf(rule),signals=trend).commands.size)
        assertNull(inputs.sample(55000,s,app).netChangeW)
    }
}
