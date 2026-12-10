package com.ruoyi.fuda;

import com.alibaba.fastjson2.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.Arrays;
import java.util.HashSet;

import static com.ruoyi.fuda.FudaMapping.alarm;
import static com.ruoyi.fuda.FudaMapping.object;
import static org.junit.jupiter.api.Assertions.*;

class FudaAlarmTypesTest {
    private JSONObject row(String deviceType, String code) {
        boolean helmet = "HELMET".equals(deviceType);
        return object("deviceType", deviceType, "deviceId", "fixture-device", "internalDeviceId", "internal-fixture",
                "deviceModel", "synthetic-model", "eventId", "opaque-event-001", "exportSequence", 42,
                "occurredAt", "2026-10-27T08:00:00Z", "receivedAt", "2026-10-27T08:00:02Z",
                "device", object("id", "internal-fixture", "source", helmet ? "DIRECT_HELMET" : "DIRECT_BELT",
                        "type", helmet ? "H" : "B"),
                "rawEvent", object("source", "device", "protocol", helmet ? "direct-helmet" : "direct-belt",
                        "type", "设备通信", "rawAlarmType", code,
                        "title", helmet ? "安全帽设备报警" : "安全带告警" + (code == null || code.isEmpty() ? "" : "（" + code + "）")));
    }

    @ParameterizedTest
    @CsvSource({
            "2,AREA_EXIT,离开工作区域报警", "3,TEMPERATURE_HIGH,温度报警",
            "4,FALL_OR_IMPACT,跌落（撞击）报警", "5,RESTRICTED_AREA_ENTRY,进入禁区报警",
            "6,IMMOBILITY,静默报警", "7,SOS,SOS 报警", "11,ELECTRIC_PROXIMITY,近电报警",
            "12,HEIGHT_EXCEEDED,登高报警"
    })
    void vendorDictionaryMapsBothDirectDeviceProtocolsWithoutChangingEvidence(String code, String expected, String name) {
        for (String deviceType : Arrays.asList("HELMET", "SAFETY_BELT")) {
            JSONObject input = row(deviceType, code), before = JSONObject.parseObject(input.toJSONString());
            JSONObject result = alarm("test", input);
            assertEquals(expected, result.getString("alarmType"), deviceType + ":" + code);
            assertEquals(code, result.getString("rawAlarmType"));
            assertEquals(name, result.getString("rawAlarmName"));
            assertEquals("SOS".equals(expected) ? "设备发起 SOS" : name, result.getString("alarmContent"));
            assertEquals(before, input, "response mapping must not alter durable evidence");
        }
    }

    @Test void removedHelmetCodeCannotBeReinterpretedAsABeltAlarm() {
        assertEquals("HELMET_REMOVED", alarm("test", row("HELMET", "1")).getString("alarmType"));
        JSONObject belt = alarm("test", row("SAFETY_BELT", "1"));
        assertEquals("UNKNOWN", belt.getString("alarmType"));
        assertEquals("1", belt.getString("rawAlarmType"));
        assertNull(belt.get("rawAlarmName"));
    }

    @ParameterizedTest
    @CsvSource({"27,BOTH_HOOKS_DETACHED,双钩未挂接", "44,SINGLE_HOOK_DETACHED,单钩未挂接", "46,LOW_ANCHOR,高作低挂"})
    void verifiedBeltPacketsMapHookAlarmsWithoutChangingEvidence(String code, String expected, String vendorName) {
        JSONObject input = row("SAFETY_BELT", code);
        String before = input.toJSONString();
        JSONObject result = alarm("test", input);
        assertEquals(expected, result.getString("alarmType"));
        assertEquals(code, result.getString("rawAlarmType"));
        assertEquals(vendorName, result.getString("rawAlarmName"));
        assertEquals(vendorName, result.getString("alarmContent"));
        assertEquals("opaque-event-001", result.getString("eventId"));
        assertEquals(before, input.toJSONString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"27", "44", "46"})
    void beltOnlyCodesNeverClassifyHelmetOrForeignProtocolAlarms(String code) {
        JSONObject helmet = alarm("test", row("HELMET", code));
        assertEquals("UNKNOWN", helmet.getString("alarmType"));
        assertEquals(code, helmet.getString("rawAlarmType"));
        assertNull(helmet.get("rawAlarmName"));
        JSONObject foreign = row("SAFETY_BELT", code);
        foreign.getJSONObject("rawEvent").put("protocol", "direct-helmet");
        assertEquals("UNKNOWN", alarm("test", foreign).getString("alarmType"));
        foreign.getJSONObject("rawEvent").remove("protocol");
        assertEquals("UNKNOWN", alarm("test", foreign).getString("alarmType"));
    }

    @ParameterizedTest
    @CsvSource({"27,BOTH_HOOKS_DETACHED", "44,SINGLE_HOOK_DETACHED", "46,LOW_ANCHOR"})
    void beltHookMappingsPreserveOriginalCodeAndName(String code, String expected) {
        JSONObject input = row("SAFETY_BELT", " " + code + " ");
        input.getJSONObject("rawEvent").put("rawAlarmName", "设备保留的原始名称");
        JSONObject result = alarm("test", input);
        assertEquals(expected, result.getString("alarmType"));
        assertEquals(" " + code + " ", result.getString("rawAlarmType"));
        assertEquals("设备保留的原始名称", result.getString("rawAlarmName"));
        for (String ambiguous : Arrays.asList("0" + code, code + ".0", code + "e0"))
            assertEquals("UNKNOWN", alarm("test", row("SAFETY_BELT", ambiguous)).getString("alarmType"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"27", "44", "46"})
    void beltHookMappingsKeepCustomFeatureAndHistoricalEvidenceGuards(String code) {
        for (String feature : Arrays.asList("doubleRelease", "lowHook", "")) {
            JSONObject configured = row("SAFETY_BELT", code);
            configured.getJSONObject("rawEvent").put("alarmFeature", feature);
            JSONObject result = alarm("test", configured);
            assertEquals("UNKNOWN", result.getString("alarmType"));
            assertEquals(code, result.getString("rawAlarmType"));
        }
        for (String title : Arrays.asList("安全带防双解告警（" + code + "）", "安全带高低挂告警（" + code + "）", null)) {
            JSONObject historical = row("SAFETY_BELT", code);
            historical.getJSONObject("rawEvent").put("title", title);
            assertEquals("UNKNOWN", alarm("test", historical).getString("alarmType"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"8", "9", "10", "13", "14", "15", "16", "17", "18", "20", "21", "22"})
    void codesWithoutConfirmedMappingsRemainUnknown(String code) {
        for (String deviceType : Arrays.asList("HELMET", "SAFETY_BELT")) {
            JSONObject input = row(deviceType, code);
            String before = input.toJSONString();
            JSONObject result = alarm("test", input);
            assertEquals("UNKNOWN", result.getString("alarmType"));
            assertNull(result.get("rawAlarmName"));
            assertEquals("设备报警（原始码：" + code + "）", result.getString("alarmContent"));
            assertEquals(code, result.getString("rawAlarmType"));
            assertEquals(before, input.toJSONString());
        }
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"安全带告警", "设备报警", "静默告警", "安全带防双解告警（6）", "安全带高低挂告警（6）",
            "安全带温度告警（6）", "安全带静默告警（6）", "安全带近电告警（6）", "安全带告警（7）",
            "安全带告警(6）", "安全带告警（6)", "安全带告警（6） extra"})
    void uncertainOrConfiguredBeltTitlesOnlyPreventMappingAndNeverInferAType(String title) {
        JSONObject input = row("SAFETY_BELT", "6");
        input.getJSONObject("rawEvent").put("title", title);
        String before = input.toJSONString();
        JSONObject result = alarm("test", input);
        assertEquals("UNKNOWN", result.getString("alarmType"));
        assertEquals("6", result.getString("rawAlarmType"));
        assertNull(result.get("rawAlarmName"));
        assertEquals("设备报警（原始码：6）", result.getString("alarmContent"));
        assertEquals(before, input.toJSONString());
    }

    @Test void matchingDefaultBeltTitlesSupportPairedAsciiAndChineseParentheses() {
        for (String title : Arrays.asList("安全带告警（6）", "安全带告警(6)")) {
            JSONObject input = row("SAFETY_BELT", "6");
            input.getJSONObject("rawEvent").put("title", title);
            assertEquals("IMMOBILITY", alarm("test", input).getString("alarmType"));
        }
    }

    @Test void structuredBeltFeatureOrMalformedTitlePreventsTheGenericDictionaryFromTakingOver() {
        for (Object feature : Arrays.asList("doubleRelease", "silent", "temperature", "", " ",
                6, Boolean.TRUE, object("feature", "silent"))) {
            JSONObject input = row("SAFETY_BELT", "6");
            input.getJSONObject("rawEvent").put("alarmFeature", feature);
            JSONObject result = alarm("test", input);
            assertEquals("UNKNOWN", result.getString("alarmType"), String.valueOf(feature));
            assertEquals("6", result.getString("rawAlarmType"));
            assertNull(result.get("rawAlarmName"));
        }
        JSONObject malformed = row("SAFETY_BELT", "6");
        malformed.getJSONObject("rawEvent").put("title", object("title", "安全带告警（6）"));
        assertEquals("UNKNOWN", alarm("test", malformed).getString("alarmType"));
    }

    @Test void independentBeltSosRemainsSosEvenWhenGenericDictionaryEvidenceIsUnavailable() {
        JSONObject input = row("SAFETY_BELT", "6");
        input.getJSONObject("rawEvent").put("title", "安全带发起 SOS");
        input.getJSONObject("rawEvent").put("alarmFeature", "doubleRelease");
        input.getJSONObject("rawEvent").put("type", "人员求助");
        JSONObject result = alarm("test", input);
        assertEquals("SOS", result.getString("alarmType"));
        assertEquals("6", result.getString("rawAlarmType"));
        assertEquals("设备发起 SOS", result.getString("alarmContent"));
        assertNull(result.get("rawAlarmName"));
    }

    @Test void currentDeviceConfigurationMustNotRewriteAnUnconfiguredHistoricalBeltAlarm() {
        JSONObject input = row("SAFETY_BELT", "6");
        JSONObject before = alarm("test", input);
        input.getJSONObject("device").put("featureConfiguration", object("doubleRelease",
                object("support", "SUPPORTED", "verification", "VERIFIED", "alarmCodes", Arrays.asList("6"))));
        assertEquals(before, alarm("test", input));
        assertEquals("IMMOBILITY", before.getString("alarmType"));
        // The same current configuration cannot repair a history row whose original title was lost.
        input.getJSONObject("rawEvent").remove("title");
        assertEquals("UNKNOWN", alarm("test", input).getString("alarmType"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "0", "99", "unknown-77", "01", "1.0", "1e0", "-1", "7,1", "HELMET_REMOVED"})
    void absentOrUnrecognizedCodesDoNotInventAClassification(String code) {
        JSONObject result = alarm("test", row("HELMET", code));
        assertEquals("UNKNOWN", result.getString("alarmType"));
        assertNull(result.get("rawAlarmName"));
        assertEquals(code == null || code.trim().isEmpty() ? null : code, result.getString("rawAlarmType"));
    }

    @Test void surroundingWhitespaceOnlyAffectsLookupAndOriginalNameWins() {
        JSONObject input = row("SAFETY_BELT", " 6 ");
        input.getJSONObject("rawEvent").put("rawAlarmName", "厂家提供的原始名称");
        JSONObject result = alarm("test", input);
        assertEquals("IMMOBILITY", result.getString("alarmType"));
        assertEquals(" 6 ", result.getString("rawAlarmType"));
        assertEquals("厂家提供的原始名称", result.getString("rawAlarmName"));
        assertEquals("静默报警", result.getString("alarmContent"));
    }

    @Test void truncatingThePublicRawCodeMustNotTurnAnUnknownCodeIntoAKnownOne() {
        String code = "1" + String.join("", java.util.Collections.nCopies(70, " ")) + "unknown-suffix";
        JSONObject result = alarm("test", row("HELMET", code));
        assertEquals("UNKNOWN", result.getString("alarmType"));
        assertEquals(64, result.getString("rawAlarmType").length());
        assertNull(result.get("rawAlarmName"));
        assertTrue(result.getString("alarmContent").length() <= 1000);
    }

    @Test void explicitSosHasPriorityOverNumbersFromADifferentReportingPath() {
        for (String marker : Arrays.asList("sourceRecordType", "type")) {
            JSONObject input = row("HELMET", "6");
            input.getJSONObject("rawEvent").put(marker, "sourceRecordType".equals(marker) ? "sos_alarm_record" : "人员求助");
            JSONObject result = alarm("test", input);
            assertEquals("SOS", result.getString("alarmType"));
            assertEquals("6", result.getString("rawAlarmType"));
            assertEquals("设备发起 SOS", result.getString("alarmContent"));
            assertNull(result.get("rawAlarmName"), "independent SOS must not inherit the ca_sos code-6 name");
        }
        JSONObject noRawCode = row("SAFETY_BELT", null);
        noRawCode.getJSONObject("rawEvent").put("type", "人员求助");
        assertEquals("SOS", alarm("test", noRawCode).getString("alarmType"));
    }

    @Test void unknownOrConflictingProvenanceCannotReuseADirectVendorNumber() {
        for (String field : Arrays.asList("protocol", "source", "sourceRecordType")) {
            JSONObject input = row("HELMET", "1");
            input.getJSONObject("rawEvent").put(field, "protocol".equals(field) ? "direct-belt" : "other-source");
            assertEquals("UNKNOWN", alarm("test", input).getString("alarmType"), field);
        }
        JSONObject split = row("HELMET", "1");
        split.getJSONObject("device").put("source", "SPLIT_HELMET");
        assertEquals("UNKNOWN", alarm("test", split).getString("alarmType"));
        JSONObject wrongDevice = row("HELMET", "1");
        wrongDevice.getJSONObject("device").put("type", "B");
        assertEquals("UNKNOWN", alarm("test", wrongDevice).getString("alarmType"));
        JSONObject unsupported = row("WATCH", "6");
        assertEquals("UNKNOWN", alarm("test", unsupported).getString("alarmType"));
        JSONObject missing = row("HELMET", "6");
        missing.getJSONObject("rawEvent").remove("protocol");
        assertEquals("UNKNOWN", alarm("test", missing).getString("alarmType"));
        missing.remove("deviceType");
        assertEquals("UNKNOWN", alarm("test", missing).getString("alarmType"));
    }

    @Test void knownOldHelmetProvenanceWorksWithoutChangingHistoricalRows() {
        JSONObject input = row("HELMET", "1");
        input.getJSONObject("rawEvent").remove("protocol");
        input.getJSONObject("rawEvent").put("sourceKey", "internal-fixture:alarm:1:2026-10-27T08:00:00Z");
        JSONObject original = JSONObject.parseObject(input.toJSONString());
        assertEquals("HELMET_REMOVED", alarm("test", input).getString("alarmType"));
        assertEquals(original, input);
        input.getJSONObject("rawEvent").put("sourceKey", "another-device:alarm:1:2026-10-27T08:00:00Z");
        assertEquals("UNKNOWN", alarm("test", input).getString("alarmType"));
        input.getJSONObject("rawEvent").remove("sourceKey");
        input.getJSONObject("rawEvent").put("sourceRecordType", "real_time_alarm");
        assertEquals("HELMET_REMOVED", alarm("test", input).getString("alarmType"));
        input.getJSONObject("device").put("source", "SPLIT_HELMET");
        assertEquals("UNKNOWN", alarm("test", input).getString("alarmType"));
    }

    @Test void mappingPreservesIdentityTimesPositionAndPublicShape() {
        JSONObject input = row("SAFETY_BELT", "4");
        input.getJSONObject("device").putAll(object("longitude", 119.2, "latitude", 26.1,
                "coordinateSystem", "GCJ02", "locationQuality", "valid", "locationSource", "gps",
                "locationReportedAt", "2026-10-27T07:59:55Z"));
        // Compare the original serialized evidence: reparsing floating-point
        // coordinates changes Double to BigDecimal even without any mutation.
        String before = input.toJSONString();
        JSONObject result = alarm("fixture-platform", input);
        assertEquals("FALL_OR_IMPACT", result.getString("alarmType"));
        assertEquals("opaque-event-001", result.getString("eventId"));
        assertEquals("fixture-device", result.getString("deviceId"));
        assertEquals("synthetic-model", result.getString("deviceModel"));
        assertEquals("fixture-platform", result.getString("sourcePlatform"));
        assertEquals("2026-10-27T08:00:00.000Z", result.getString("occurredAt"));
        assertEquals("2026-10-27T08:00:02.000Z", result.getString("receivedAt"));
        assertEquals("LAST_KNOWN", result.getString("positionSource"));
        assertEquals(5d, result.getDouble("positionAgeSeconds"));
        assertEquals("2026-10-27T07:59:55.000Z", result.getJSONObject("position").getString("positionTime"));
        assertEquals(new HashSet<>(Arrays.asList("sourcePlatform", "deviceType", "deviceId", "deviceModel",
                "eventId", "occurredAt", "receivedAt", "alarmType", "alarmContent", "rawAlarmType", "rawAlarmName",
                "alarmOrigin", "positionSource", "position", "positionAgeSeconds")), result.keySet());
        assertEquals(before, input.toJSONString());
        assertEquals(result, alarm("fixture-platform", input), "a repeated query must be deterministic");
    }
}
