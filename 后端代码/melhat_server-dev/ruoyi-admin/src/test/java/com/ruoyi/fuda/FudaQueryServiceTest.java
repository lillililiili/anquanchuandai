package com.ruoyi.fuda;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.guardian.*;
import com.ruoyi.helmet.service.DirectHelmetAccess;
import com.ruoyi.melhat.direct.DirectHelmetProperties;
import com.ruoyi.melhat.belt.DirectBeltProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.time.Instant;
import java.util.*;
import static com.ruoyi.fuda.FudaMapping.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FudaQueryServiceTest {
    private final AdminLedgerStore ledger=mock(AdminLedgerStore.class);
    private final GuardianStore guardian=mock(GuardianStore.class);
    private final DirectHelmetAccess access=mock(DirectHelmetAccess.class);
    private final DirectBeltAccess beltAccess=mock(DirectBeltAccess.class);
    private final FudaAlarmJournal journal=mock(FudaAlarmJournal.class);
    private final FudaProperties p=FudaAuthTest.properties();
    private FudaQueryService service(){return service(journal);}
    private FudaQueryService service(FudaAlarmJournal alarms){return new FudaQueryService(p,ledger,guardian,alarms,new DirectHelmetProperties(),new DirectBeltProperties(),access,beltAccess,FudaAuthTest.CLOCK);}
    private FudaAuth.Principal principal(){return new FudaAuth.Principal("fuda-test",p.getApplications().get("fuda-test"),FudaAuthTest.KEY);}
    private void register(){
        when(ledger.read()).thenReturn(object("devices",JSONArray.of(object("id","device-12","type","HELMET","source","DIRECT_HELMET","deviceNumber","real-1","portalDeviceId","real-1","lifecycle","IN_STOCK"))));
        when(guardian.snapshot()).thenReturn(object("devices",JSONArray.of(object("id","real-1","source","DIRECT_HELMET","online",true,"battery",80,"batteryReportedAt","2026-10-27T07:59:50Z","batteryFreshness","CURRENT"))));
        when(access.status("real-1")).thenReturn(object("online",false));
    }
    @Test void entireUnauthorizedBatchIsRejectedBeforeTelemetryRead(){
        register();JSONObject input=object("devices",JSONArray.of(object("deviceType","HELMET","deviceId","real-1"),object("deviceType","HELMET","deviceId","other")));
        assertEquals(40301,assertThrows(FudaException.class,()->service().query("statuses",principal(),input)).code);verifyNoInteractions(guardian);
    }
    @Test void externalIdIsUsedAndLiveDisconnectOverridesPausedSnapshot(){
        register();JSONObject result=service().query("statuses",principal(),object("devices",JSONArray.of(object("deviceType","HELMET","deviceId","real-1"))));
        JSONObject item=(JSONObject)((List<?>)result.get("items")).get(0);assertEquals("real-1",item.getString("deviceId"));assertEquals("OFFLINE",item.getString("onlineStatus"));assertEquals("STALE",item.getJSONObject("battery").getString("validity"));assertNull(item.get("deviceModel"));
        assertEquals(40301,assertThrows(FudaException.class,()->service().query("positions",principal(),object("devices",JSONArray.of(object("deviceType","HELMET","deviceId","device-12"))))).code);
    }
    @Test void simulatedOrDuplicateReferencesAreNeverExported(){
        register();JSONObject input=object("devices",JSONArray.of(object("deviceType","HELMET","deviceId","real-1"),object("deviceType","HELMET","deviceId","real-1")));
        assertEquals(40001,assertThrows(FudaException.class,()->service().query("statuses",principal(),input)).code);
        ledger.read().getJSONArray("devices").getJSONObject(0).put("demo",true);
        assertEquals(40301,assertThrows(FudaException.class,()->service().query("statuses",principal(),input)).code);
    }
    @Test void alarmsDefaultTo100AndPreserveCommittedEmptyWatermark(){
        register();when(journal.highWatermark()).thenReturn(23L);when(journal.scan(eq(0L),eq(100),anySet())).thenReturn(new FudaAlarmJournal.AlarmPage(Collections.emptyList(),23L,false));
        JSONObject page=service().query("alarms",principal(),object("cursor",null));
        assertEquals(23,FudaCursor.decode(principal(),Collections.singleton("HELMET:real-1"),page.getString("nextCursor")));assertFalse(page.getBooleanValue("hasMore"));
        verify(journal).scan(0L,100,Collections.singleton("HELMET:real-1"));verifyNoInteractions(guardian);
        assertEquals(40001,assertThrows(FudaException.class,()->service().query("alarms",principal(),object("cursor",null,"limit",501))).code);
    }
    @Test void expiredOrAheadCursorIsAnExplicitRecoveryError(){
        register();when(journal.retainedFloor()).thenReturn(10L);
        assertEquals(41001,assertThrows(FudaException.class,()->service().query("alarms",principal(),object("cursor",null))).code);
        when(journal.retainedFloor()).thenReturn(0L);when(journal.highWatermark()).thenReturn(10L);
        String cursor=FudaCursor.encode(principal(),Collections.singleton("HELMET:real-1"),11);
        assertEquals(40903,assertThrows(FudaException.class,()->service().query("alarms",principal(),object("cursor",cursor))).code);
    }
    @Test void disabledAssetStaysAuthorizedForHistoryButCannotAppearOnline(){
        register();ledger.read().getJSONArray("devices").getJSONObject(0).put("lifecycle","DISABLED");when(access.status("real-1")).thenReturn(object("online",true));
        JSONObject result=service().query("statuses",principal(),object("devices",JSONArray.of(object("deviceType","HELMET","deviceId","real-1"))));
        assertEquals("OFFLINE",((JSONObject)((List<?>)result.get("items")).get(0)).getString("onlineStatus"));
    }
    @ParameterizedTest
    @CsvSource({
            "ca_sip_sos,0,SOS", "ca_sos,7,SOS", "ca_sos,1,HELMET_REMOVED",
            "ca_sos,2,AREA_EXIT", "ca_sos,3,TEMPERATURE_HIGH", "ca_sos,4,FALL_OR_IMPACT",
            "ca_sos,5,RESTRICTED_AREA_ENTRY", "ca_sos,6,IMMOBILITY", "ca_sos,11,ELECTRIC_PROXIMITY",
            "ca_sos,12,HEIGHT_EXCEEDED", "ca_sos,999,UNKNOWN"
    })
    void eachHelmetReportIsQueryableWhileTheSameCaseIsStillOpen(String action, String raw, String expected) {
        register();
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE", "sa", ""));
        WearableBusinessStore sql = new WearableBusinessStore(jdbc);
        JSONObject device = object("id", "real-1", "deviceNumber", "real-1", "source", "DIRECT_HELMET",
                "type", "H", "active", true);
        sql.load("guardian", null, () -> object("version", 1, "stations", new JSONArray(), "people", new JSONArray(),
                "bindings", new JSONArray(), "devices", JSONArray.of(device), "events", new JSONArray()));
        GuardianIngest ingest = new GuardianIngest(new GuardianStore(mock(GuardianHatArchive.class), sql));
        HelmetBusinessJournal reports = new HelmetBusinessJournal(jdbc);
        FudaQueryService query = service(new FudaAlarmJournal(jdbc));
        String firstTime = "2026-11-04T03:55:49.992Z", laterTime = "2026-12-16T07:57:04.233Z";
        JSONObject first = helmetReport(device, action, raw, 10, firstTime, 110.25);
        reports.event(first);
        ingest.projectDirectEvent(first);
        JSONObject start = object("cursor", null, "limit", 1);
        JSONObject originalPage = query.query("alarms", principal(), start);
        JSONObject original = originalPage.getJSONArray("items").getJSONObject(0);
        assertEquals(first.getString("eventId"), original.getString("eventId"));
        assertEquals(firstTime, original.getString("occurredAt"));
        assertFalse(originalPage.getBooleanValue("hasMore"));

        JSONObject later = helmetReport(device, action, raw, 11, laterTime, 111.75);
        reports.event(later);
        assertNotEquals(first.getString("eventId"), later.getString("eventId"));
        ingest.projectDirectEvent(later);
        ingest.projectDirectEvent(later); // retry of the very same durable source
        JSONArray cases = sql.read("guardian").state.getJSONArray("events");
        assertEquals(2, cases.size());
        assertEquals(1, cases.getJSONObject(0).getIntValue("reportCount"));
        assertEquals(1, cases.getJSONObject(1).getIntValue("reportCount"));
        assertEquals("待认领", cases.getJSONObject(0).getString("status"));

        JSONObject next = object("cursor", originalPage.getString("nextCursor"), "limit", 1);
        JSONObject incremental = query.query("alarms", principal(), next);
        assertEquals(1, incremental.getJSONArray("items").size());
        JSONObject alarm = incremental.getJSONArray("items").getJSONObject(0);
        assertNotNull(alarm.getString("eventId"));
        assertNotEquals(original.getString("eventId"), alarm.getString("eventId"));
        assertEquals("real-1", alarm.getString("deviceId"));
        assertEquals(expected, alarm.getString("alarmType"));
        assertEquals(raw, alarm.getString("rawAlarmType"));
        assertEquals("DEVICE", alarm.getString("alarmOrigin"));
        assertEquals(laterTime, alarm.getString("occurredAt"));
        assertEquals(laterTime, alarm.getString("receivedAt"));
        assertEquals(111.75, alarm.getJSONObject("position").getDoubleValue("longitude"), 0.000001);
        assertFalse(incremental.getBooleanValue("hasMore"));
        assertEquals(incremental, query.query("alarms", principal(), next));
        JSONObject reread = query.query("alarms", principal(), start);
        assertTrue(reread.getBooleanValue("hasMore"));
        assertEquals(original, reread.getJSONArray("items").getJSONObject(0));
        assertEquals(originalPage.getString("nextCursor"), reread.getString("nextCursor"));
        assertTrue(query.query("alarms", principal(), object("cursor", incremental.getString("nextCursor")))
                .getJSONArray("items").isEmpty());
    }

    private static JSONObject helmetReport(JSONObject device, String action, String raw, long id, String at, double lng) {
        return object("device", device, "deviceId", device.getString("id"), "act", action, "rawType", raw,
                "sourceRecordType", "ca_sip_sos".equals(action) ? "sos_alarm_record" : "real_time_alarm",
                "sourceRecordId", id, "receivedAt", at, "receivedMillis", Instant.parse(at).toEpochMilli(),
                "longitude", lng, "latitude", 30.5, "coordinateSystem", "GCJ02", "locationQuality", "valid",
                "locationReportedAt", at);
    }

    @Test void mappedHistoricalAlarmKeepsIdentityCursorScopeAndSourceEvidence(){
        register();
        Set<String> scope=Collections.singleton("HELMET:real-1");
        JSONObject rawEvent=object("source","device","protocol","direct-helmet","sourceRecordType","real_time_alarm",
                "rawAlarmType","6","type","设备通信");
        JSONObject row=object("deviceType","HELMET","deviceId","real-1","eventId","historical-alarm-6",
                "occurredAt","2026-10-20T01:02:03Z","receivedAt","2026-10-27T07:00:00Z",
                "rawEvent",rawEvent,"exportSequence",5L);
        String before=row.toJSONString();
        when(journal.highWatermark()).thenReturn(10L);
        when(journal.scan(0L,1,scope)).thenReturn(new FudaAlarmJournal.AlarmPage(Collections.singletonList(row),5L,true));
        when(journal.scan(5L,1,scope)).thenReturn(new FudaAlarmJournal.AlarmPage(Collections.emptyList(),10L,false));

        JSONObject first=service().query("alarms",principal(),object("cursor",null,"limit",1));
        JSONObject item=(JSONObject)((List<?>)first.get("items")).get(0);
        assertEquals("IMMOBILITY",item.getString("alarmType"));
        assertEquals("6",item.getString("rawAlarmType"));
        assertEquals("historical-alarm-6",item.getString("eventId"));
        assertEquals("2026-10-20T01:02:03.000Z",item.getString("occurredAt"));
        assertEquals("2026-10-27T07:00:00.000Z",item.getString("receivedAt"));
        assertEquals("HELMET",item.getString("deviceType"));assertEquals("real-1",item.getString("deviceId"));
        assertFalse(item.containsKey("rawEvent"));assertFalse(item.containsKey("exportSequence"));
        assertTrue(first.getBooleanValue("hasMore"));
        assertEquals(5L,FudaCursor.decode(principal(),scope,first.getString("nextCursor")));
        assertEquals(before,row.toJSONString(),"reading a mapped alarm must not rewrite journal evidence");

        JSONObject repeated=service().query("alarms",principal(),object("cursor",null,"limit",1));
        assertEquals(first,repeated,"retrying the same page must keep the same event IDs and cursor");
        JSONObject next=service().query("alarms",principal(),object("cursor",first.getString("nextCursor"),"limit",1));
        assertTrue(((List<?>)next.get("items")).isEmpty());assertFalse(next.getBooleanValue("hasMore"));
        assertEquals(10L,FudaCursor.decode(principal(),scope,next.getString("nextCursor")));
        assertEquals(before,row.toJSONString());
        verify(journal,times(2)).scan(0L,1,scope);verify(journal).scan(5L,1,scope);
        verifyNoInteractions(guardian,access,beltAccess);
    }
}
