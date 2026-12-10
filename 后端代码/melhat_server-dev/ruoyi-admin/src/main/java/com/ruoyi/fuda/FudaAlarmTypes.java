package com.ruoyi.fuda;

import com.alibaba.fastjson2.JSONObject;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Pure response mapping for the direct-device ca_sos dictionary, never a device capability list. */
final class FudaAlarmTypes {
    static final class Result {
        final String type;
        final String content;
        final String vendorName;

        Result(String type, String content, String vendorName) {
            this.type = type;
            this.content = content;
            this.vendorName = vendorName;
        }
    }

    private static final Map<String, Result> DIRECT_CODES;
    private static final Map<String, Result> BELT_CODES;
    static {
        Map<String, Result> codes = new LinkedHashMap<>();
        // Vendor device protocol 250916, p.16. The helmet/belt manuals additionally
        // confirm that code 3's temperature alarm is triggered above its threshold.
        add(codes, "1", "HELMET_REMOVED", "脱帽报警");
        add(codes, "2", "AREA_EXIT", "离开工作区域报警");
        add(codes, "3", "TEMPERATURE_HIGH", "温度报警");
        add(codes, "4", "FALL_OR_IMPACT", "跌落（撞击）报警");
        add(codes, "5", "RESTRICTED_AREA_ENTRY", "进入禁区报警");
        add(codes, "6", "IMMOBILITY", "静默报警");
        add(codes, "7", "SOS", "SOS 报警");
        add(codes, "11", "ELECTRIC_PROXIMITY", "近电报警");
        add(codes, "12", "HEIGHT_EXCEEDED", "登高报警");
        // Other common-vendor codes (including 17/18/20/21/22) remain UNKNOWN.
        DIRECT_CODES = Collections.unmodifiableMap(codes);
        Map<String, Result> beltCodes = new LinkedHashMap<>();
        // Verified direct-belt ca_sos packets: the same code/message pairs occur
        // in 18 immutable device receipts, with no per-device alarm overrides.
        // These meanings do not extend to helmet packets or infer alarm timing.
        add(beltCodes, "27", "BOTH_HOOKS_DETACHED", "双钩未挂接");
        add(beltCodes, "44", "SINGLE_HOOK_DETACHED", "单钩未挂接");
        add(beltCodes, "46", "LOW_ANCHOR", "高作低挂");
        BELT_CODES = Collections.unmodifiableMap(beltCodes);
    }

    private FudaAlarmTypes() { }

    private static void add(Map<String, Result> codes, String code, String type, String name) {
        codes.put(code, new Result(type, "SOS".equals(type) ? "设备发起 SOS" : name, name));
    }

    static Result classify(JSONObject row, JSONObject event, String rawType) {
        // Preserve the established, independently identified SOS path. Its raw type
        // does not necessarily use the ca_sos number dictionary (e.g. it can be 0).
        if ("sos_alarm_record".equals(event.getString("sourceRecordType"))
                || "人员求助".equals(event.getString("type"))) {
            return new Result("SOS", "设备发起 SOS", null);
        }
        if (hasDirectDictionaryEvidence(row, event) && rawType != null
                && (!"SAFETY_BELT".equals(row.getString("deviceType")) || hasDefaultBeltAlarmEvidence(event, rawType))) {
            String code = rawType.trim();
            // A belt cannot produce a helmet-removed classification from this map.
            if (!("1".equals(code) && !"HELMET".equals(row.getString("deviceType")))) {
                Result found = DIRECT_CODES.get(code);
                if (found != null) return found;
            }
            if ("SAFETY_BELT".equals(row.getString("deviceType"))) {
                Result found = BELT_CODES.get(code);
                if (found != null) return found;
            }
        }
        String publicCode = rawType == null ? null : rawType.substring(0, Math.min(rawType.length(), 64));
        return new Result("UNKNOWN", "设备报警" + (publicCode == null ? "" : "（原始码：" + publicCode + "）"), null);
    }

    private static boolean hasDefaultBeltAlarmEvidence(JSONObject event, String rawType) {
        // The original belt ingest can override a vendor number via a verified
        // per-device feature configuration, e.g. code 6 can mean doubleRelease.
        // Older journals omitted alarmFeature, but retained the first title:
        // every configured feature uses a specific title; only the default branch
        // writes the generic title below. Treat it solely as provenance, never as
        // a Chinese-name-to-alarmType mapping. Missing or ambiguous history stays
        // UNKNOWN; today's device configuration must not reinterpret past events.
        if (event.get("alarmFeature") != null) return false;
        Object title = event.get("title");
        if (!(title instanceof String)) return false;
        return title.equals("安全带告警（" + rawType + "）")
                || title.equals("安全带告警(" + rawType + ")");
    }

    private static boolean hasDirectDictionaryEvidence(JSONObject row, JSONObject event) {
        String deviceType = row.getString("deviceType");
        boolean helmet = "HELMET".equals(deviceType), belt = "SAFETY_BELT".equals(deviceType);
        if (!helmet && !belt) return false;
        String expectedProtocol = helmet ? "direct-helmet" : "direct-belt";
        String expectedSource = helmet ? "DIRECT_HELMET" : "DIRECT_BELT";
        String eventSource = event.getString("source");
        if (eventSource != null && !"device".equals(eventSource)) return false;
        String record = event.getString("sourceRecordType");
        if (record != null && !"real_time_alarm".equals(record)) return false;
        JSONObject device = row.getJSONObject("device");
        String source = device == null ? null : device.getString("source");
        if (source != null && !expectedSource.equals(source)) return false;
        if (device != null && device.getString("type") != null) {
            String type = device.getString("type");
            if (helmet ? !("H".equals(type) || "HELMET".equals(type))
                    : !("B".equals(type) || "BELT".equals(type))) return false;
        }
        String protocol = event.getString("protocol");
        if (protocol != null) return expectedProtocol.equals(protocol);

        // Only the old direct-helmet path predates protocol. Match the provenance
        // that the durable journal already admits; a display title is not proof.
        if (!helmet || !expectedSource.equals(source)) return false;
        if ("real_time_alarm".equals(record)) return true;
        String internalId = row.getString("internalDeviceId");
        if (internalId == null && device != null) internalId = device.getString("id");
        String sourceKey = event.getString("sourceKey");
        return internalId != null && !internalId.isEmpty() && sourceKey != null
                && sourceKey.startsWith(internalId + ":alarm:");
    }
}
