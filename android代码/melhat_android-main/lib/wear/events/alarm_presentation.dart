import '../belt_alarm_names.dart';
import '../data.dart';

// Mirrors the portal's alarm-list.js. Only the confirmed ca_sos codes overlap
// with belt alarms. An SOS assistance record has a separate protocol meaning.
const _sharedCodes = {'2', '3', '4', '5', '6', '7', '11', '12'};
final _genericHelmet = RegExp(r'^安全帽告警(?:[（(]([^）)]+)[）)])?$');

String? alarmTitle(JsonMap event) {
  if (event['protocol'] != 'direct-helmet') return beltAlarmTitle(event);
  final title = event['title'] as String?;
  final source = idOf(event['sourceRecordType']);
  if (title == null || source.isNotEmpty && source != 'real_time_alarm') {
    return title;
  }
  final match = _genericHelmet.firstMatch(title);
  if (match == null) return title;
  final code = idOf(event['rawAlarmType'] ?? match[1]).trim();
  if (match[1] != null && match[1] != code) return title;
  if (code == '1') return '脱帽报警';
  return _sharedCodes.contains(code) ? beltAlarmNames[code] : title;
}

// Group only the labels in the picker, never the alarm rows. Individual
// geofence titles include a place name; the portal offers one fence type.
String alarmTypeLabel(JsonMap row) => row['type'] == 'geofence'
    ? '电子围栏'
    : idOf(row['alarmName'] ?? row['type']).trim();

// Legacy dates with no offset are Beijing wall times, regardless of phone zone.
final _zone = RegExp(r'(Z|[+-]\d{2}:?\d{2})$');
final _minuteOnly = RegExp(r'[T ]\d{2}:\d{2}(Z|[+-]\d{2}:?\d{2})?$');

String _withZone(String value) =>
    value.isEmpty || _zone.hasMatch(value) ? value : '$value+08:00';

String alarmTimeLabel(String value) {
  final instant = DateTime.tryParse(_withZone(value));
  if (instant == null) return '时间未知';
  final beijing = instant.toUtc().add(const Duration(hours: 8));
  return beijing
      .toIso8601String()
      .substring(0, _minuteOnly.hasMatch(value) ? 16 : 19)
      .replaceFirst('T', ' ');
}

String alarmOccurredAt(JsonMap event) {
  final instant = [event['occurredAt'], event['observedAt'], event['createdAt']]
      .map((value) => idOf(value).trim())
      .firstWhere((value) => value.isNotEmpty, orElse: () => '');
  final date = idOf(event['date']).trim(), time = idOf(event['time']).trim();
  if (date.isNotEmpty &&
      time.isNotEmpty &&
      !alarmTimeLabel(instant).startsWith('$date $time')) {
    // Delayed delivery must not move an older alarm ahead of recent ones.
    return '${date}T$time+08:00';
  }
  return _withZone(instant);
}

/// Order all visible event IDs before paging. A pending SOS keeps its alert
/// styling and home banner, but cannot displace a newer event in the inbox.
List<JsonMap> newestAlarms(Iterable<JsonMap> events) {
  final indexed = [
    for (final (i, row) in events.indexed)
      (
        row: row,
        index: i,
        occurred: DateTime.tryParse(_withZone(idOf(row['occurredAt']))),
        created: DateTime.tryParse(_withZone(idOf(row['createdAt']))),
      ),
  ];
  int newest(DateTime? a, DateTime? b) {
    if (a == null) return b == null ? 0 : 1;
    return b == null ? -1 : b.compareTo(a);
  }

  indexed.sort((a, b) {
    final time = newest(a.occurred, b.occurred);
    if (time != 0) return time;
    final created = newest(a.created, b.created);
    return created != 0 ? created : a.index.compareTo(b.index);
  });
  return [for (final entry in indexed) entry.row];
}
