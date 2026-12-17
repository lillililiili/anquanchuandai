import test from 'node:test';
import assert from 'node:assert/strict';
import { createStore, seed } from '../src/mock/data.js';
import { alarmOptions, alarmRows, alarmStamp, presentAlarm, validAlarmRange } from '../src/lib/alarm-list.js';

const helmet = (id, code, createdAt, overrides = {}) => ({
  id, protocol: 'direct-helmet', sourceRecordType: 'real_time_alarm', rawAlarmType: code,
  title: '安全帽告警（' + code + '）', type: '设备通信', status: '待认领', deviceId: 'test-helmet',
  date: '2026-12-16', time: '15:55', createdAt, ...overrides,
});
const first = helmet('one', '1', '2026-12-16T07:55:46.180Z');
const next = helmet('two', '1', '2026-12-16T07:55:49.270Z', { status: '处理中' });
const sos = helmet('sos', '0', '2026-11-16T03:41:21.611Z', {
  date: '2026-11-16', time: '11:41', title: '安全帽发起 SOS', type: '人员求助', sourceRecordType: 'sos_alarm_record',
});
const snapshot = () => {
  const db = createStore(null, { demoMode: false });
  const source = seed();
  source.events = [sos, first, next, helmet('silent', '6', '2026-12-16T07:55:45Z')];
  db.replaceRemote(source);
  return db;
};

test('已授权事件的具体名称生成选项，同名去重且不填充不存在的类型', () => {
  const db = snapshot();
  assert.equal(db.event(first.id).title, '脱帽报警');
  assert.equal(first.title, '安全帽告警（1）');
  assert.deepEqual(alarmOptions(db.state.events).sort(), ['安全帽发起 SOS', '脱帽报警', '静默告警'].sort());
  assert.deepEqual(alarmOptions([]), []);
  assert.equal(db.event(sos.id).type, '人员求助');
});

test('按发生时间精确倒序，过往待认领 SOS 不挡住新报警；相同分钟可独立筛选', () => {
  const rows = snapshot().state.events;
  assert.deepEqual(alarmRows(rows, {}).map(e => e.id), ['two', 'one', 'silent', 'sos']);
  assert.equal(alarmStamp(next), '2026-12-16 15:55:49');
  assert.deepEqual(alarmRows(rows, { type: '脱帽报警', status: '处理中', q:'helmet' }).map(e => e.id), ['two']);
  assert.deepEqual(alarmRows(rows, { type: '脱帽报警', q: 'other' }), []);
  assert.equal(rows[0].id, 'sos');
});

test('北京时间按天包含起止两端，兼容单端和旧设备时间，拒绝反向区间', () => {
  const a = helmet('a', '1', '2026-12-15T16:00:00Z', {time:'00:00'});
  const b = helmet('b', '1', '2026-12-17T15:59:59.990Z', {date:'2026-12-17',time:'23:59'});
  const c = helmet('c', '1', '2026-12-17T16:00:00Z', {date:'2026-12-18',time:'00:00'});
  const list = [a, b, c, sos];
  const ids = filters => alarmRows(list, filters).map(e => e.id);
  assert.deepEqual(ids({from:'2026-12-16',to:'2026-12-17'}), ['b','a']);
  assert.deepEqual(ids({from:'2026-12-16',to:'2026-12-16'}), ['a']);
  assert.deepEqual(ids({from:'2026-12-18'}), ['c']);
  assert.deepEqual(ids({to:'2026-12-15'}), ['sos']);
  assert.equal(validAlarmRange({from:'2026-12-18',to:'2026-12-17'}),false);
  assert.equal(alarmStamp({...a, date:'2026-11-02', time:'12:15'}), '2026-11-02 12:15');
});

test('分体帽、围栏及未知类型按各自来源处理，不混淆佩戴状态和告警', () => {
  const split = {...first, protocol:'split-helmet', title:'分体帽跌落告警', observedAt:'2026-12-14T17:12:02Z', date:'2026-12-15', time:'01:12'};
  const fence = {...first, type:'电子围栏', title:'进入围栏：甲区'};
  assert.equal(alarmStamp(split),'2026-12-15 01:12:02');
  assert.deepEqual(alarmRows([fence,split], {type:'电子围栏'}), [fence]);
  assert.deepEqual(alarmOptions([split,fence]).sort(), ['分体帽跌落告警','电子围栏'].sort());
});

test('只翻译已确认的直连告警和自动生成的时间线，保留人员备注、未知码与其他协议', () => {
  const original = { ...first, timeline: [{ text: '检测到安全帽告警（1）' }, { text: '核实安全帽告警（1）' }] };
  const result = presentAlarm(original);
  assert.equal(result.timeline[0].text, '检测到脱帽报警');
  assert.equal(result.timeline[1].text, original.timeline[1].text);
  assert.equal(original.timeline[0].text, '检测到安全帽告警（1）');
  for (const item of [helmet('other',77), {...first,protocol:'split-helmet'}, {...first,rawAlarmType:'6'}, sos]) {
    assert.equal(presentAlarm(item).title, item.title);
  }
});
