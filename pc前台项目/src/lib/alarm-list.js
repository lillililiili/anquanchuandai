import { formatBeijingDateTime } from './date-time.js';
import { BELT_ALARM_NAMES, beltAlarmTitle } from '../../../shared/belt-alarm-names.mjs';

// Only these ca_sos codes are confirmed for the direct helmet. Other devices have their own dictionaries.
const helmetNames = new Map(['2','3','4','5','6','7','11','12'].map(code => [code, BELT_ALARM_NAMES[code]]));
helmetNames.set('1', '脱帽报警');

export function presentAlarm(event) {
  let title = beltAlarmTitle(event);
  if (event.protocol === 'direct-helmet' && (!event.sourceRecordType || event.sourceRecordType === 'real_time_alarm')) {
    const match = /^安全帽告警(?:[（(]([^）)]+)[）)])?$/.exec(title);
    const code = String(event.rawAlarmType ?? match?.[1] ?? '').trim();
    if (match && (!match[1] || match[1] === code)) title = helmetNames.get(code) || title;
  }
  const result = { ...event, title };
  if (title !== event.title && Array.isArray(event.timeline)) {
    result.timeline = event.timeline.map(entry => entry.text === '检测到' + event.title
      ? { ...entry, text: '检测到' + title } : entry);
  }
  return result;
}

function typeOf(event) {
  // Fence titles contain a site-specific name. Keep the existing notification deep link.
  return event.type === '电子围栏' ? event.type : event.title || event.type;
}

export function alarmOptions(events) {
  return [...new Set(events.map(typeOf).filter(Boolean))].sort((a, b) => a.localeCompare(b, 'zh-CN'));
}

export function validAlarmRange({ from, to }) {
  return !from || !to || from <= to;
}

export function alarmStamp(event) {
  const stamp = formatBeijingDateTime(event.occurredAt || event.observedAt || event.createdAt);
  const original = [event.date, event.time].filter(Boolean).join(' ');
  // For delayed reports the event's wall clock takes precedence over its insertion time.
  return original && !stamp.startsWith(original) ? original : stamp;
}

export function alarmRows(events, filters) {
  const { from, to, type, status } = filters;
  const term = String(filters.q || '').trim().toLowerCase();
  return events.filter(item => (!term || String(item.deviceId || '').toLowerCase().includes(term))
      && (!type || typeOf(item) === type) && (!status || item.status === status))
    .map(item => ({ item, stamp: alarmStamp(item) }))
    .filter(({ stamp }) => (!from || stamp.slice(0, 10) >= from) && (!to || stamp.slice(0, 10) <= to))
    .sort((a, b) => b.stamp.localeCompare(a.stamp) || (Date.parse(b.item.createdAt) - Date.parse(a.item.createdAt) || 0))
    .map(row => row.item);
}
