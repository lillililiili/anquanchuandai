"""Run against a disposable, network-isolated MySQL container only."""
import unittest, json, sys, subprocess, os
from datetime import datetime, timezone
from pathlib import Path
from copy import deepcopy
from split_day import plan, apply_plan, read_plan, dump, mysql, val, START, END

def history():
    stamps = ['2026-11-04T03:55:49.992Z','2026-12-16T07:55:46.269Z','2026-12-16T07:55:49.995Z']
    times = [int(datetime.fromisoformat(t.replace('Z','+00:00')).timestamp()*1000) for t in stamps]
    old = dict(id='HE-old',version=4,deviceId='hat',personId='P1',station='A',siteId='S',bindingId='B',
        status='待认领',title='安全帽告警（1）',protocol='direct-helmet',source='device',type='设备通信',
        createdAt=stamps[0],date='2026-11-04',time='11:55',rawAlarmType='1',sourceRecordId=20,
        sourceRecordType='real_time_alarm',sourceKey='helmet-event:HE-old',eventGroupKey='old',reportCount=3,
        lastReportedAt=stamps[-1],snapshot={'personName':'worker'},locationLng='1',observations=[],
        sourceRecords=[dict(type='real_time_alarm',id=20+i,receivedAt=t) for i,t in enumerate(stamps)],
        timeline=[dict(time='11:55',text='检测到安全帽告警（1）'),dict(time='12:00',text='曾跟进')]+
        [dict(time=t,text='设备再次上报同类告警，已合并至此事件（累计 %s 次）'%(i+2)) for i,t in enumerate(stamps[1:])])
    links=[]
    for i,(t,ms) in enumerate(zip(stamps,times)):
        r=dict(eventId='HE-old',deviceId='hat',siteId='S',personId='P1',personName='worker',station='A',bindingId='B',
            act='ca_sos',rawType='1',device={'id':'hat'},sourceRecordType='real_time_alarm',sourceRecordId=20+i,
            receivedAt=t,receivedMillis=ms,longitude=str(i+1),eventGroupKey='old')
        if i:r['initialReport']=deepcopy(links[0])
        links.append(r)
    return old,links

class Migration(unittest.TestCase):
    def test_preserves_old_status_evidence_and_historical_owner(self):
        old,links=history()
        by_id=deepcopy(old)
        result, pairs=plan(old,links[1:])
        self.assertEqual(old,by_id)
        self.assertEqual(result['sourceRecords'],old['sourceRecords'][:1])
        self.assertEqual(result['timeline'],old['timeline'][:2])
        self.assertEqual(result['lastReportedAt'],old['createdAt'])
        self.assertEqual([e['title'] for _,e in pairs],['脱帽报警']*2)
        self.assertEqual([e['locationLng'] for _,e in pairs],['2','3'])
        self.assertEqual(len({e['id'] for _,e in pairs}),2)
        for link,event in pairs:
            self.assertEqual(event['id'],link['eventId'])
            self.assertEqual(event['reportCount'],1)
            self.assertEqual(event['date'],'2026-12-16')
            self.assertEqual(event['time'],'15:55')
            self.assertNotIn('initialReport',link)
    def test_no_reassignment_or_loss_of_user_actions(self):
        old,links=history()
        old['timeline'].append(dict(time='17:00',text='已联络',actorId='u'))
        with self.assertRaises(ValueError): plan(old,links[1:])
        old,links=history()
        links[2]['personId']='other'
        with self.assertRaises(ValueError): plan(old,links[1:])
        old,links=history()
        old['status']='已核验'
        with self.assertRaises(ValueError): plan(old,links[1:])
    def test_days_and_distinct_sos(self):
        self.assertEqual(START,1797350400000)
        self.assertEqual(END-START,86400000)
        old,links=history()
        old.update(rawAlarmType='0',sourceRecordType='sos_alarm_record',type='人员求助',title='安全帽发起 SOS')
        for l,s in zip(links,old['sourceRecords']):
            l.update(act='ca_sip_sos',rawType='0',sourceRecordType='sos_alarm_record')
            s['type']='sos_alarm_record'
        _,pairs=plan(old,links[1:])
        self.assertEqual(pairs[0][1]['type'],'人员求助')
        self.assertEqual(pairs[0][1]['title'],'安全帽发起 SOS')
    def test_mysql_atomicity_and_reentry(self):
        name=os.environ['TEST_MYSQL']
        self.assertTrue(name.startswith('alarm-isolated-'))
        row=json.loads(subprocess.check_output(['docker','inspect',name]))[0]
        self.assertEqual(row['HostConfig']['NetworkMode'],'none')
        self.assertFalse(row['HostConfig']['Binds'])
        db=lambda query:mysql(name,query)
        db("ALTER DATABASE `new-helmet` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;")
        schema=Path(__file__).resolve().parents[2]/'ruoyi-admin/src/main/resources/db'
        db((schema/'20261023_helmet_business.sql').read_text(encoding='utf8')+(schema/'20261026_wearable_business.sql').read_text(encoding='utf8'))
        old,links=history()
        db("INSERT INTO wearable_business_meta(namespace,revision,imported_at) VALUES('guardian',42,0);"
           "INSERT INTO wearable_business_document VALUES('guardian','seq','scalar','999');"
           "INSERT INTO helmet_event_group VALUES('old','HE-old','{}');"
           "INSERT INTO wearable_event(namespace,collection_key,record_key,record_id,sort_order,body) VALUES('guardian','events','HE-old','HE-old',0,"+val(dump(old))+");")
        for i,r in enumerate(links):
            db("INSERT INTO helmet_event_link VALUES('HE-old','old','real_time_alarm',%s,'hat',%s,%s,1,0);"%(20+i,r['receivedMillis'],val(dump(r))))
        for i,v in enumerate(old['timeline']):
            a=dict(kind='timeline',ordinal=i,value=v,eventId='HE-old')
            db("INSERT INTO wearable_event_action(namespace,collection_key,record_key,event_id,sort_order,body) VALUES('guardian','$eventActions','HE-old:timeline:%s','HE-old',%s,%s);"%(i,i,val(dump(a))))
        p=read_plan(db)
        self.assertEqual(len(p['moves']),2)
        db("UPDATE wearable_event_action SET body='{}' WHERE sort_order=3;")
        with self.assertRaises(RuntimeError):apply_plan(db,p)
        self.assertEqual(db('select count(*) from wearable_event;'),'1')
        db("UPDATE wearable_event_action SET body="+val(dump(a))+" WHERE sort_order=3;")
        apply_plan(db,p)
        self.assertEqual(db('select count(*) from wearable_event;'),'3')
        self.assertEqual(db('select count(distinct event_id) from helmet_event_link;'),'3')
        self.assertEqual(db('select count(*) from wearable_event_action;'),'4')
        self.assertEqual(db('select count(*) from wearable_event_action where event_id="HE-old";'),'2')
        self.assertEqual(db('select revision from wearable_business_meta;'),'43')
        self.assertFalse(read_plan(db)['moves'])
        self.assertRaises(RuntimeError,apply_plan,db,p)

if __name__=='__main__':unittest.main()
