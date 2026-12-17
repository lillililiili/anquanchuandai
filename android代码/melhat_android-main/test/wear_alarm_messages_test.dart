import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:rolling_intelligence_headband/wear/core.dart';
import 'package:rolling_intelligence_headband/wear/events/events_page.dart';
import 'package:rolling_intelligence_headband/wear/events/event_models.dart';
import 'package:rolling_intelligence_headband/wear/shared_backend.dart';
import 'package:rolling_intelligence_headband/wear/shared_models.dart';
import 'wear_session_test.dart'
    show MemoryCredentials, transport, identity, reply;

JsonMap helmet(String id, String code, String createdAt) => {
  'id': id,
  'deviceId': 'helmet-1',
  'type': '设备通信',
  'protocol': 'direct-helmet',
  'sourceRecordType': 'real_time_alarm',
  'title': '安全帽告警（$code）',
  'rawAlarmType': code,
  'createdAt': createdAt,
  'status': '待认领',
  'version': 2,
};

SharedBackend backend(List<JsonMap> events) => SharedBackend(
  (method, path, {data, query, contentType}) async {
    expect(method, 'GET');
    expect(path, '/api/guardian/v1/mobile/context');
    return {'events': events};
  },
  () => 'site-1',
  () => 1,
);

void main() {
  final oldSos = {
    ...helmet('sos', '0', '2026-11-16T03:41:21.611Z'),
    'title': '安全帽发起 SOS',
    'type': '人员求助',
    'sourceRecordType': 'sos_alarm_record',
  };
  final first = helmet('one', '1', '2026-12-16T07:55:46.180Z');
  final second = {
    ...helmet('two', '1', '2026-12-16T07:55:49.270Z'),
    'status': '处理中',
  };

  test(
    'legacy helmet names match the portal without changing source or SOS workflow',
    () {
      final model = SharedModels({});
      for (final entry in const {
        '1': '脱帽报警',
        '2': '离开工作区域告警',
        '3': '温度告警',
        '4': '跌落（撞击）告警',
        '5': '进入禁区告警',
        '6': '静默告警',
        '7': 'SOS 告警',
        '11': '近电告警',
        '12': '登高告警',
      }.entries) {
        final source = helmet('one', entry.key, '2026-12-16T07:55:46Z');
        final row = model.event(source);
        final event = WearEvent.fromJson(row);
        expect(event.alarmLabel, entry.value);
        expect(event.alarmDescription, entry.value);
        expect(event.isSos, isFalse);
        expect(row['rawAlarmType'], entry.key);
        expect(source['title'], '安全帽告警（${entry.key}）');
      }
      expect(WearEvent.fromJson(model.event(oldSos)).isSos, isTrue);
      for (final source in [
        oldSos,
        {...first, 'title': '设备自定义报警'},
        {...first, 'rawAlarmType': '6'},
        {...first, 'protocol': 'split-helmet'},
        {...first, 'sourceRecordType': 'sos_alarm_record'},
        helmet('other', '17', '2026-12-16T07:55:46Z'),
      ]) {
        expect(model.event(source)['alarmName'], source['title']);
      }
    },
  );

  test(
    'same helmet alerts stay independent across paging, refresh, status and detail',
    () async {
      final rows = [oldSos, first, second];
      final api = backend(rows);
      Future<List<JsonMap>> page(int n, [JsonMap query = const {}]) async {
        final result = await api.route(
          'GET',
          '/api/v1/events',
          query: {'current': n, 'size': 2, ...query},
        );
        return jsonList(result['records']);
      }

      expect((await page(1)).map((e) => e['id']), ['two', 'one']);
      expect((await page(2)).single['id'], 'sos');
      expect((await page(1, {'type': 'sos'})).single['id'], 'sos');
      expect((await page(1, {'statuses': 'handling'})).single['id'], 'two');
      final detail = WearEvent.fromJson(
        await api.route('GET', '/api/v1/events/two'),
      );
      expect(detail.alarmLabel, '脱帽报警');
      expect(detail.version, 2);
      rows.add(helmet('new', '6', '2026-12-16T09:35:02.693Z'));
      expect((await page(1)).map((e) => e['id']), ['new', 'two']);
      expect((await page(2)).map((e) => e['id']), ['one', 'sos']);
    },
  );

  test(
    'occurrence precedes receipt with Beijing wall clock and stable same-second ties',
    () async {
      final api = backend([
        {...first, 'date': '2026-11-04', 'time': '12:15'},
        {...second, 'createdAt': '2026-12-16T15:55:49.000+08:00'},
        {...first, 'id': 'third', 'createdAt': '2026-12-16T07:55:49.998Z'},
        {
          ...first,
          'id': 'split',
          'protocol': 'split-helmet',
          'title': '分体帽跌落告警',
          'observedAt': '2026-12-15T03:55:02Z',
          'createdAt': '2026-12-17T00:00:00Z',
        },
      ]);
      final page = await api.route('GET', '/api/v1/events');
      final rows = jsonList(page['records']);
      expect(rows.map((e) => e['id']), ['third', 'two', 'split', 'one']);
      expect(
        DateTime.parse(rows.last['occurredAt']),
        DateTime.utc(2026, 11, 4, 4, 15),
      );
      expect(rows[2]['alarmName'], '分体帽跌落告警');
    },
  );

  testWidgets(
    'type picker includes later pages, deduplicates titles only, and combines with status',
    (tester) async {
      SharedPreferences.setMockInitialValues({});
      tester.view.physicalSize = const Size(360, 920);
      tester.view.devicePixelRatio = 1;
      tester.platformDispatcher.textScaleFactorTestValue = 1.5;
      addTearDown(() {
        tester.view.resetPhysicalSize();
        tester.view.resetDevicePixelRatio();
        tester.platformDispatcher.clearTextScaleFactorTestValue();
      });
      final session =
          WearSession(
              credentials: MemoryCredentials(),
              mock: false,
              dio: transport((r) {
                expect(r.path, '/api/guardian/v1/mobile/context');
                return reply({
                  'events': [
                    oldSos,
                    first,
                    second,
                    for (var n = 0; n < 24; n++)
                      helmet('recent-$n', '6', '2026-12-17T06:05:02Z'),
                  ],
                }, raw: true);
              }),
            )
            ..initialized = true
            ..token = 'test'
            ..siteId = 'site-1'
            ..me = identity(user: 'events');
      addTearDown(session.dispose);
      await tester.pumpWidget(
        WearScope(
          session: session,
          child: const MaterialApp(home: EventsPage()),
        ),
      );
      await tester.pumpAndSettle();
      expect(find.textContaining('共 27 条'), findsOneWidget);
      expect(find.text('脱帽报警'), findsNothing);
      await tester.tap(find.text('全部类型'));
      await tester.pumpAndSettle();
      expect(find.text('脱帽报警'), findsOneWidget);
      expect(find.text('安全帽发起 SOS'), findsOneWidget);
      expect(find.text('温度告警'), findsNothing);
      // The text of a checked menu item is inside an IgnorePointer.
      Finder menuAction(String label) => find
          .ancestor(of: find.text(label), matching: find.byType(InkWell))
          .hitTestable();
      await tester.tap(menuAction('脱帽报警'));
      await tester.pumpAndSettle();
      expect(find.textContaining('共 2 条'), findsOneWidget);
      expect(find.byKey(const ValueKey('wear-event-two')), findsOneWidget);
      expect(find.text('2026-12-16 15:55:49'), findsOneWidget);
      await tester.tap(find.byKey(const ValueKey('event-status-processing')));
      await tester.pumpAndSettle();
      expect(find.textContaining('共 1 条'), findsOneWidget);
      expect(find.byKey(const ValueKey('wear-event-two')), findsOneWidget);
      await tester.tap(find.byKey(const ValueKey('event-alarm-type')));
      await tester.pumpAndSettle();
      await tester.tap(menuAction('全部类型'));
      await tester.pumpAndSettle();
      await tester.tap(find.byKey(const ValueKey('event-status-processing')));
      await tester.pumpAndSettle();
      expect(find.textContaining('共 27 条'), findsOneWidget);
      expect(tester.takeException(), isNull);
    },
  );

  test(
    'only translate auto-generated timeline entries for a legacy alarm',
    () async {
      final api = backend([
        {
          ...first,
          'timeline': [
            {'text': '检测到安全帽告警（1）'},
            {'text': '核实安全帽告警（1）'},
          ],
        },
      ]);
      final actions = jsonList(
        await api.route('GET', '/api/v1/events/one/actions'),
      );
      expect(actions.map((e) => e['action']), ['检测到脱帽报警', '核实安全帽告警（1）']);
    },
  );
}
