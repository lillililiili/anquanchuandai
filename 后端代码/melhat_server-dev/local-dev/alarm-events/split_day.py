"""One-time repair of the 2026-12-16 (Asia/Shanghai) pending direct helmet cases.

Call read_plan first. Only apply a freshly checked plan with the business writer
stopped. The caller must retain the original plan and a verified database backup.
No replay to ingest, Fuda journal, push outbox or device. Python 3.6 compatible.
"""
import collections
import datetime
import hashlib
import json
import subprocess
import uuid
from copy import deepcopy

START, END = 1797350400000, 1797436800000
CN = datetime.timezone(datetime.timedelta(hours=8))
TITLES = {'1': '脱帽报警', '2': '离开工作区域告警', '3': '温度告警', '4': '跌落（撞击）告警',
          '5': '进入禁区告警', '6': '静默告警', '7': 'SOS 告警', '11': '近电告警', '12': '登高告警'}
FIELDS = ('siteId', 'areaId', 'personId', 'bindingId', 'deviceId', 'station')
E = "namespace='guardian' AND collection_key='events'"
A = "namespace='guardian' AND collection_key='$eventActions'"
DAY = "received_at>=%d AND received_at<%d AND source_type IN ('sos_alarm_record','real_time_alarm')" % (START, END)

def check(ok, error):
    if not ok:
        raise ValueError(error)

def dump(obj):
    return json.dumps(obj, ensure_ascii=False, separators=(',', ':'))

def sha(value):
    return hashlib.sha256(value.encode('utf8')).hexdigest()

def val(value):
    if value is None:
        return 'NULL'
    if isinstance(value, int):
        return str(value)
    return "CONVERT(X'%s' USING utf8mb4) COLLATE utf8mb4_unicode_ci" % str(value).encode('utf8').hex()

def mysql(container, query):
    run = subprocess.run(['docker','exec','-i',container,'sh','-c',
        'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --default-character-set=utf8mb4 -uroot -N -B -r --skip-reconnect new-helmet'],
        input=query.encode('utf8'),stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=45)
    if run.returncode:
        raise RuntimeError('Database statement rejected: '+run.stderr.decode('utf8','replace').split(':',1)[0][:68])
    return run.stdout.decode('utf8').strip()

def plan(old, links):
    check(old.get('status')=='待认领' and not old.get('verification') and not old.get('claimedBy')
          and old['protocol']=='direct-helmet','case has been acted on or is not direct')
    current = deepcopy(old)
    refs = current['sourceRecords']
    check(len(refs)==old['reportCount'] and len(links)<len(refs),'inconsistent source count')
    check(links and len(current['timeline'])>len(links),'timeline mismatch')
    # Restrict the edit to the exact auto-generated suffix. An operator entry must never move.
    tail = current['timeline'][-len(links):]
    lookup = {(r['sourceRecordType'],str(r['sourceRecordId'])):r for r in links}
    check(len(lookup)==len(links),'duplicate source')
    moves=[]
    for ref, action in zip(refs[-len(links):],tail):
        link=lookup.get((ref['type'],str(ref['id'])))
        check(link and link['eventId']==old['id'] and link['eventGroupKey']==old['eventGroupKey']
              and link['receivedAt']==ref['receivedAt'] and START<=int(link['receivedMillis'])<END,
              'unmatched receipt or wrong day')
        check(action.get('time')==link['receivedAt'] and not action.get('actorId') and not action.get('actorName')
              and action.get('text','').startswith('设备再次上报同类告警，已合并至此事件'),'unrelated timeline entry')
        check(all((old.get(k) or '')==(link.get(k) or '') for k in FIELDS)
              and str(old.get('rawAlarmType'))==str(link.get('rawType')),'identity mismatch')
        sos = link['sourceRecordType']=='sos_alarm_record'
        check(link['act']==('ca_sip_sos' if sos else 'ca_sos') and old['type']==('人员求助' if sos else '设备通信'),'action mismatch')
        check(not old.get('workId') and not link.get('work'), 'manual review required for work-bound cases')
        key=sha('receipt:'+ref['type']+':'+str(ref['id']))
        eid='HE-'+str(uuid.uuid5(uuid.NAMESPACE_URL,'wearables/helmet-event/'+key))
        body=deepcopy(link)
        body.pop('initialReport',None)
        body.update(eventId=eid,eventGroupKey=key)
        stamp=datetime.datetime.fromtimestamp(int(link['receivedMillis'])/1000.0,CN)
        title='安全帽发起 SOS' if sos else TITLES[str(link['rawType'])]
        snap=dict(deviceId=link['deviceId'],personName=link.get('personName') or '',workName='待分配')
        event=dict(id=eid,eventGroupKey=key,protocol='direct-helmet',type=old['type'],title=title,source='device',
                   sourceKey='helmet-event:'+eid,sourceRecordId=ref['id'],sourceRecordType=ref['type'],
                   rawAlarmType=link.get('rawType'),sourceRecords=[ref],reportCount=1,lastReportedAt=ref['receivedAt'],
                   status='待认领',version=1,createdAt=ref['receivedAt'],date=stamp.strftime('%Y-%m-%d'),
                   time=stamp.strftime('%H:%M'),locationLng=link.get('longitude'),locationLat=link.get('latitude'),
                   externalId='',externalStatus='未关联外部工单',workId='',snapshot=snap,observations=[],
                   timeline=[dict(time=ref['receivedAt'],text='检测到'+title)])
        for k in FIELDS+('locationReportedAt','locationQuality','locationSource','coordinateSystem','accuracyMeters'):
            if link.get(k) is not None:
                event[k]=link[k]
        moves.append((body,event))
    current['sourceRecords']=refs[:-len(links)]
    current['timeline']=current['timeline'][:-len(links)]
    current['reportCount']=len(current['sourceRecords'])
    current['lastReportedAt']=max(r['receivedAt'] for r in current['sourceRecords'])
    current['version']+=1
    return current,moves

def read_plan(db):
    grouped=collections.defaultdict(list)
    sql=("SELECT event_id,group_key,source_type,source_record_id,received_at,projected,closure_version,HEX(body)"
         " FROM helmet_event_link WHERE "+DAY+" ORDER BY received_at,source_record_id")
    for row in db(sql).splitlines():
        eid,key,src,rid,ms,projected,closed,h=row.split('\t')
        text=bytes.fromhex(h).decode('utf8')
        link=json.loads(text)
        check(str(link['sourceRecordId'])==rid and link['sourceRecordType']==src and link['eventId']==eid
              and link['eventGroupKey']==key and str(link['receivedMillis'])==ms,'link key mismatch')
        if not link.get('initialReport'):
            continue
        check(projected=='1' and closed=='0','unprojected or handled report')
        grouped[eid].append((link,text))
    result={'parents':[],'moves':[]}
    for eid,pairs in grouped.items():
        raw=bytes.fromhex(db("SELECT HEX(body) FROM wearable_event WHERE "+E+" AND record_key="+val(eid))).decode('utf8')
        old=json.loads(raw)
        check(old['id']==eid,'wrong event')
        parent, changes=plan(old,[pair[0] for pair in pairs])
        result['parents'].append([raw,parent])
        for i,(body,event) in enumerate(changes):
            ordinal=len(parent['timeline'])+i
            key=eid+':timeline:'+str(ordinal)
            action_text=bytes.fromhex(db("SELECT HEX(body) FROM wearable_event_action WHERE "+A+" AND record_key="+val(key))).decode('utf8')
            action=json.loads(action_text)
            check(action['value']==old['timeline'][ordinal] and action['eventId']==eid and action['ordinal']==ordinal,'action index mismatch')
            newaction=dict(eventId=event['id'],kind='timeline',ordinal=0,value=event['timeline'][0])
            for k in ('personId','deviceId','siteId','areaId'):
                if event.get(k) is not None:
                    newaction[k]=event[k]
            prior=next(text for link,text in pairs if link['sourceRecordId']==body['sourceRecordId'])
            result['moves'].append([prior,body,event,key,action_text,newaction])
    result['moves'].sort(key=lambda m:-m[1]['receivedMillis'])
    return result

def apply_plan(db, prepared):
    n=len(prepared['moves'])
    if not n:
        return
    # An assertion failure violates the temporary PK; batch mode aborts the session
    # without COMMIT. No schema changes, triggers, application callbacks or deletes.
    sql=['CREATE TEMPORARY TABLE split_assertion (k INT PRIMARY KEY) ENGINE=InnoDB',
         'INSERT INTO split_assertion VALUES(0)','START TRANSACTION',
         "SELECT revision INTO @rev FROM wearable_business_meta WHERE namespace='guardian' FOR UPDATE",
         'SELECT COALESCE(MIN(sort_order),0) INTO @base FROM wearable_event WHERE '+E]
    def assert_one():
        sql.append('INSERT INTO split_assertion SELECT 0 WHERE ROW_COUNT()<>1')
    for text,parent in prepared['parents']:
        sql.append("UPDATE wearable_event SET body="+val(dump(parent))+" WHERE "+E+" AND record_key="+val(parent['id'])+" AND SHA2(body,256)="+val(sha(text)))
        assert_one()
    for rank,(oldlink,body,event,oldkey,oldaction,newaction) in enumerate(prepared['moves']):
        eid,group=event['id'],event['eventGroupKey']
        sql.append('INSERT INTO helmet_event_group(group_key,open_event_id,initial_body) VALUES('+','.join(map(val,[group,eid,dump(body)]))+')')
        sql.append('UPDATE helmet_event_link SET event_id='+val(eid)+',group_key='+val(group)+',body='+val(dump(body))
                   +' WHERE source_type='+val(event['sourceRecordType'])+' AND source_record_id='+val(int(event['sourceRecordId']))
                   +' AND projected=1 AND closure_version=0 AND SHA2(body,256)='+val(sha(oldlink)))
        assert_one()
        fields=['guardian','events',eid,eid,event['deviceId'],event.get('personId'),event.get('siteId'),event.get('areaId'),'device',int(body['receivedMillis'])]
        sql.append('INSERT INTO wearable_event(namespace,collection_key,record_key,record_id,device_id,person_id,site_id,area_id,source,observed_at,sort_order,body) VALUES('
                   +','.join(map(val,fields))+',@base-'+str(n-rank)+','+val(dump(event))+')')
        sql.append('UPDATE wearable_event_action SET record_key='+val(eid+':timeline:0')+',event_id='+val(eid)+',body='+val(dump(newaction))
                   +' WHERE '+A+' AND record_key='+val(oldkey)+' AND SHA2(body,256)='+val(sha(oldaction)))
        assert_one()
    sql.append("UPDATE wearable_business_document SET body=CAST(body AS UNSIGNED)+"+str(n)+" WHERE namespace='guardian' AND collection_key='seq' AND body REGEXP '^[0-9]+$'")
    assert_one()
    sql.append("UPDATE wearable_business_meta SET revision=revision+1 WHERE namespace='guardian' AND revision=@rev")
    assert_one()
    sql.append('COMMIT')
    db(';\n'.join(sql)+';')
