"""Validate the query/push contracts and synthetic alarm mapping examples locally."""
from pathlib import Path
import json
import re
import subprocess

from jsonschema import Draft202012Validator, RefResolver
from openapi_spec_validator import validate

ROOT = Path(__file__).resolve().parent
REPO = ROOT.parents[3]


def read(path):
    return json.loads(path.read_text(encoding='utf-8'))


def structural(value):
    if isinstance(value, dict):
        return {k: structural(v) for k, v in value.items()
                if k not in ('description', 'summary') and not k.startswith('x-')}
    if isinstance(value, list):
        return [structural(v) for v in value]
    return value


def main():
    query = read(ROOT / 'openapi.json')
    push = read(ROOT.parent / 'fuda-push/openapi.json')
    validate(query)
    validate(push)
    examples = {
        'positions-request': 'DeviceQuery', 'statuses-request': 'DeviceQuery',
        'alarms-request': 'AlarmQuery', 'positions-success': 'PositionResponse',
        'positions-unknown': 'PositionResponse', 'statuses-success': 'StatusResponse',
        'statuses-belt-success': 'StatusResponse', 'alarms-success': 'AlarmResponse',
        'alarms-unknown': 'AlarmResponse', 'alarms-empty': 'AlarmResponse',
        'alarms-mapped': 'AlarmResponse', 'alarms-temperature-unconfirmed': 'AlarmResponse',
        'alarms-belt-double-hook': 'AlarmResponse', 'alarms-belt-single-hook': 'AlarmResponse',
        'alarms-belt-low-anchor': 'AlarmResponse', 'alarms-helmet-hook-unknown': 'AlarmResponse',
        'error-response': 'ErrorResponse',
    }
    for name, schema in examples.items():
        Draft202012Validator({'$ref': '#/components/schemas/' + schema},
                             resolver=RefResolver.from_schema(query)).validate(
                                 read(ROOT / 'examples' / (name + '.json')))
    for kind in ('position', 'status', 'alarm'):
        Draft202012Validator({'$ref': '#/components/schemas/' + kind.upper() + 'Event'},
                             resolver=RefResolver.from_schema(push)).validate(
                                 read(ROOT.parent / 'fuda-push/examples' / (kind + '.json')))

    # This source already supplied a raw name. The generic UNKNOWN projection
    # retains that evidence, but its display content still uses the raw code.
    unknown_example = read(ROOT / 'examples/alarms-temperature-unconfirmed.json')['data']['items'][0]
    assert unknown_example['alarmType'] == 'UNKNOWN'
    assert unknown_example['rawAlarmType'] == '20'
    assert unknown_example['rawAlarmName'] == '体温报警'
    assert unknown_example['alarmContent'] == '设备报警（原始码：20）'

    matrix = read(ROOT / 'alarm-mapping.json')
    java = (ROOT.parents[1] / 'ruoyi-admin/src/main/java/com/ruoyi/fuda/FudaAlarmTypes.java').read_text(encoding='utf-8')
    entries = re.findall(r'add\((codes|beltCodes), "([^"]+)", "([^"]+)", "([^"]+)"\);', java)
    implemented = {code: (alarm_type, name, ('SAFETY_BELT',) if source == 'beltCodes'
                         else ('HELMET',) if code == '1' else ('HELMET', 'SAFETY_BELT'))
                   for source, code, alarm_type, name in entries}
    documented = {row['rawAlarmType']: (row['alarmType'], row['rawAlarmName'], tuple(row['deviceTypes']))
                  for row in matrix['mappings']}
    assert implemented == documented, 'Published dictionary and Java adapter differ'
    common_codes = {'1', '2', '3', '4', '5', '6', '7', '11', '12'}
    belt_codes = {'27', '44', '46'}
    assert {code for source, code, _, _ in entries if source == 'codes'} == common_codes
    assert {code for source, code, _, _ in entries if source == 'beltCodes'} == belt_codes
    assert set(documented) == common_codes | belt_codes, 'Only the confirmed vendor codes may be classified'
    assert len(entries) == len(implemented), 'Duplicate vendor codes in Java dictionaries'
    assert len(matrix['mappings']) == len(documented), 'Duplicate vendor codes in published dictionary'
    assert all(kind != 'UNKNOWN' for kind, _, _ in documented.values())
    hook_examples = {'27':'alarms-belt-double-hook', '44':'alarms-belt-single-hook', '46':'alarms-belt-low-anchor'}
    for code, example_name in hook_examples.items():
        sample = read(ROOT / 'examples' / (example_name + '.json'))['data']['items'][0]
        kind, name, scope = documented[code]
        assert scope == ('SAFETY_BELT',) and sample['deviceType'] == 'SAFETY_BELT'
        assert (sample['rawAlarmType'], sample['alarmType'], sample['rawAlarmName'], sample['alarmContent']) == (code, kind, name, name)
    helmet_sample = read(ROOT / 'examples/alarms-helmet-hook-unknown.json')['data']['items'][0]
    assert helmet_sample['deviceType'] == 'HELMET' and helmet_sample['alarmType'] == 'UNKNOWN'
    assert helmet_sample['rawAlarmType'] == '27' and helmet_sample['rawAlarmName'] is None
    assert helmet_sample['alarmContent'] == '设备报警（原始码：27）'
    public_types = query['components']['schemas']['AlarmItem']['properties']['alarmType']['enum']
    active = {v[0] for v in documented.values()}
    reserved = set(matrix['reservedAlarmTypes'])
    assert active.isdisjoint(reserved)
    assert 'LOW_BATTERY' in reserved
    assert 'UNKNOWN' not in active | reserved, 'UNKNOWN is the generic fallback, not a vendor mapping'
    assert active | reserved | {'UNKNOWN'} == set(public_types)
    alarm_schema = query['components']['schemas']['AlarmItem']['properties']['alarmType']
    assert alarm_schema['x-vendor-code-map'] == matrix['mappings']
    assert alarm_schema['x-reserved-values'] == matrix['reservedAlarmTypes']
    assert query['info']['version'] == matrix['revision']
    assert push['components']['schemas']['AlarmItem'] == query['components']['schemas']['AlarmItem']

    # Compare the validation shape against the repository baseline, excluding only
    # documentation and extension annotations. No new fields or enum values allowed.
    for path, current in ((ROOT / 'openapi.json', query), (ROOT.parent / 'fuda-push/openapi.json', push)):
        rel = path.relative_to(REPO).as_posix()
        baseline = json.loads(subprocess.check_output(['git', 'show', 'HEAD:' + rel], cwd=REPO))
        assert structural(baseline['components']['schemas']) == structural(current['components']['schemas'])
        assert structural(baseline['paths']) == structural(current['paths'])
        assert structural(baseline['components']['securitySchemes']) == structural(current['components']['securitySchemes'])
    print(json.dumps({'openapiDocuments': 2, 'queryExamples': len(examples), 'pushExamples': 3,
                      'mappingRevision': matrix['revision'], 'vendorCodes': len(documented),
                      'commonVendorCodes': len(common_codes), 'beltOnlyVendorCodes': len(belt_codes),
                      'standardMappings': len(active), 'reservedEnumValues': len(reserved),
                      'preservedEnumValues': len(public_types),
                      'wireSchemaUnchanged': True, 'dictionaryMatchesJava': True, 'passed': True}))


if __name__ == '__main__':
    main()
