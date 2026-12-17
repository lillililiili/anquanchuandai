<script setup>
import { workBusinessEnabled, eventSource } from '@/lib/work-business';
import { computed, reactive, watch, watchEffect } from "vue";
import AppButton from "@/components/ui/AppButton.vue";
import AppEmpty from "@/components/ui/AppEmpty.vue";
import AppField from "@/components/ui/AppField.vue";
import AppIcon from "@/components/ui/AppIcon.vue";
import AppInput from "@/components/ui/AppInput.vue";
import AppPanel from "@/components/ui/AppPanel.vue";
import AppSelect from "@/components/ui/AppSelect.vue";
import AppStatCards from "@/components/ui/AppStatCards.vue";
import AppTable from "@/components/ui/AppTable.vue";
import AppTag from "@/components/ui/AppTag.vue";
import FilterBar from "@/components/layout/FilterBar.vue";
import PageHeading from "@/components/layout/PageHeading.vue";
import EventLocation from "@/components/domain/EventLocation.vue";
import VideoFrame from "@/components/domain/VideoFrame.vue";
import { db } from "@/mock/runtime";
import { session, filtersOf } from "@/stores/session";
import { events, revision, statusColor } from "@/lib/queries";
import { toast } from "@/stores/notify";
import { externalStatusPresentation, hasExternalSource } from '@/lib/external-status';
import { eventVideoSupported } from '@/lib/person-equipment';
import { alarmOptions, alarmRows, alarmStamp, validAlarmRange } from '@/lib/alarm-list';

const workEnabled = computed(() => { revision(); return workBusinessEnabled(db); });
const typeOptions = computed(() => {
  revision();
  return [["", "全部"], ...alarmOptions(events())];
});
const statusOptions = [["", "全部"], "待现场核验", "待认领", "处理中", "已核验"];
const columns = ["事件编号", "类型", "人员", "设备编号", "发生时间", "状态", "操作"];

const empty = { q: "", from: "", to: "", type: "", status: "" };
const draft = reactive({ ...empty, ...filtersOf("alarms") });

// A global notice can select fence alarms while this page is already open.
watch(() => session.filters.alarms, (value = {}) => {
  Object.assign(draft, empty, value);
});

const alarms = computed(() => {
  revision();
  return alarmRows(events(), filtersOf("alarms"));
});

const openSos = computed(() => alarms.value.filter((item) => item.type === "人员求助" && item.status !== "已核验"));
const leadSos = computed(() => openSos.value[0] || null);
const sosSelected = computed(() => selectedAlarm.value?.type === "人员求助" && selectedAlarm.value?.status !== "已核验");

watchEffect(() => {
  const current = alarms.value.find((item) => item.id === session.event) || alarms.value[0];
  if (current && session.event !== current.id) session.event = current.id;
});

const selectedAlarm = computed(() => {
  revision();
  return alarms.value.find((item) => item.id === session.event) || null;
});

const selectedWork = computed(() => {
  revision();
  return selectedAlarm.value ? db.work(selectedAlarm.value.workId) : null;
});

const summaryCards = computed(() => {
  revision();
  const count = (status) => alarms.value.filter((item) => item.status === status).length;
  return [
    { icon: "alarm-warning-line", label: "待现场核验", value: count("待现场核验"), unit: "", color: "yellow" },
    { icon: "file-list-3-line", label: "待认领", value: count("待认领"), unit: "", color: "cyan" },
    { icon: "settings-3-line", label: "处理中", value: count("处理中"), unit: "", color: "cyan" },
  ];
});

function applyFilters() {
  if (!validAlarmRange(draft)) return toast("结束日期不能早于开始日期", true);
  session.filters.alarms = { ...draft };
}

function resetFilters() {
  session.filters.alarms = {};
  Object.assign(draft, empty);
}

function selectAlarm(event, id) {
  if (event.target.closest("a, button")) return;
  session.event = id;
}

async function claimAlarm(id) {
  try {
    await db.claim(id);
    toast("事件已认领");
  } catch (error) {
    toast(error.message || "操作失败", true);
  }
}

function typeIcon(item) {
  return (
    {
      位置异常: "map-pin-line",
      人员求助: "alarm-warning-fill",
      电子围栏: "shape-line",
      低电量: "battery-low-line",
      安全带挂接: "link-unlink",
      生命体征: "heart-pulse-line",
    }[item.type] || "alarm-warning-fill"
  );
}

function rowClass(item) {
  return {
    selected: item.id === session.event,
    "is-sos": item.type === "人员求助" && item.status !== "已核验",
    "is-hot": item.status === "待认领" || item.status === "待现场核验",
    "is-live": item.status === "处理中",
    "is-done": item.status === "已核验",
  };
}
</script>

<template>
  <div class="split-detail bounded-split">
    <div class="list-detail-column">
      <PageHeading title="告警与核验" subtitle="设备异常与现场核验协同">
        <template #actions>
          <AppStatCards :items="summaryCards" variant="mini" />
        </template>
      </PageHeading>
      <a v-if="leadSos" class="sos-call" :href="'#/event/' + leadSos.id">
        <span class="sos-call-mark">SOS</span>
        <span class="sos-call-copy">
          <strong>{{ leadSos.snapshot?.personName || '未关联人员设备' }} 正在求助</strong>
          <small>{{ leadSos.title }} · {{ leadSos.deviceId }} · {{ alarmStamp(leadSos) }}<template v-if="openSos.length > 1"> · 另有 {{ openSos.length - 1 }} 起 SOS</template></small>
        </span>
        <span class="sos-call-go">立即响应</span>
      </a>
      <FilterBar class="alarm-filters" data-form="filters" @submit="applyFilters" @reset="resetFilters">
        <AppField label="设备编号">
          <AppInput v-model="draft.q" name="q" placeholder="请输入设备编号" />
        </AppField>
        <div class="field alarm-dates" role="group" aria-label="日期范围">
          <span>日期范围</span>
          <div class="alarm-dates-inputs">
            <AppInput v-model="draft.from" name="from" type="date" placeholder="开始日期" aria-label="开始日期" :max="draft.to || undefined" />
            <span>至</span>
            <AppInput v-model="draft.to" name="to" type="date" placeholder="结束日期" aria-label="结束日期" :min="draft.from || undefined" />
          </div>
        </div>
        <AppField label="事件类型">
          <AppSelect v-model="draft.type" name="type" :options="typeOptions" />
        </AppField>
        <AppField label="核验状态">
          <AppSelect v-model="draft.status" name="status" :options="statusOptions" />
        </AppField>
      </FilterBar>
      <div class="panel alarms-table list-detail-table">
        <AppTable :rows="alarms" :reset-key="[session.station, session.filters.alarms]" v-slot="{ rows: pageRows }" :columns="columns" :empty="!alarms.length">
          <tr
            v-for="item in pageRows"
            :key="item.id"
            data-action="select-event"
            :data-id="item.id"
            :class="rowClass(item)"
            @click="selectAlarm($event, item.id)"
          >
            <td>{{ item.id }}</td>
            <td>
              <AppIcon :name="typeIcon(item)" :color="item.type === '人员求助' ? 'red' : statusColor(item.status)" />
              <AppTag v-if="item.type === '人员求助'" color="red">SOS</AppTag>
              {{ item.title }}
            </td>
            <td>{{ item.snapshot?.personName || '未关联人员' }}</td>
            <td>{{ item.deviceId }}</td>
            <td>{{ alarmStamp(item) }}</td>
            <td><AppTag :color="statusColor(item.status)">{{ item.status }}</AppTag></td>
            <td>
              <a v-if="item.type === '人员求助' && item.status !== '已核验'" class="btn small danger sos-row-go" :href="'#/event/' + item.id" @click.stop>立即响应</a>
              <AppButton v-else-if="item.status === '待认领' && item.permissions?.['events:claim']" tone="small primary" @click.stop="claimAlarm(item.id)">马上认领</AppButton>
              <a v-else-if="item.status !== '已核验'" class="btn small primary" :href="'#/event/' + item.id" @click.stop>去核验</a>
              <a v-else class="btn small" :href="'#/event/' + item.id" @click.stop>查看</a>
            </td>
          </tr>
        </AppTable>
      </div>
    </div>
    <AppPanel title="事件摘要" :extra-class="sosSelected ? 'alarm-detail is-sos' : 'alarm-detail'">
      <template v-if="selectedAlarm">
        <div v-if="sosSelected" class="sos-now"><b>SOS</b><span>{{ selectedAlarm.snapshot?.personName || '未关联人员设备' }} 正在求助，请立即响应</span></div>
        <h3><AppIcon :name="sosSelected ? 'alarm-warning-fill' : 'alarm-warning-line'" :color="sosSelected ? 'red' : 'yellow'" />　{{ selectedAlarm.title }}</h3>
        <dl class="info compact">
          <dt>人员 · 设备</dt>
          <dd>{{ selectedAlarm.snapshot?.personName || '未关联人员' }} · {{ selectedAlarm.deviceId }}</dd>
          <template v-if="workEnabled">
          <dt>作业名称</dt>
          <dd>{{ selectedAlarm.snapshot.workName }}</dd>
          <dt>作业编号</dt>
          <dd>{{ selectedAlarm.workId || "—" }}</dd>
          <dt>事发作业监护人</dt>
          <dd>{{ selectedAlarm.snapshot?.supervisorName || '历史未记录' }}</dd>
          </template>
          <dt>告警认领人</dt><dd>{{ selectedAlarm.claimedByName || '待认领' }}</dd>
          <dt>核验人</dt><dd>{{ selectedAlarm.verification?.actorName || '尚未核验' }}</dd>
          <dt>发生时间</dt>
          <dd>{{ alarmStamp(selectedAlarm) }}</dd>
        </dl>
        <div v-if="selectedAlarm.type === '设备通信' || selectedAlarm.type === '安全带挂接'" class="warning-box" style="margin-top:15px">
          <h3 style="font-size:15px">连接或挂接信号不直接判定穿戴违规</h3>
          <small>平台仅进行监测、通信、核验与记录，不作为违规判定依据。</small>
        </div>
        <div class="detail-section">
          <h3>事件来源</h3>
          <dl class="info compact"><dt>上报来源</dt><dd>{{ eventSource(selectedAlarm, db.device(selectedAlarm.deviceId)) }}</dd></dl>
          <dl v-if="workEnabled && hasExternalSource(selectedAlarm)" class="info compact">
            <dt>原安监事件</dt>
            <dd>{{ selectedAlarm.externalId || selectedAlarm.externalRecordId || selectedAlarm.externalSource || selectedAlarm.externalSystem }}</dd>
            <dt>当前状态</dt>
            <dd :class="externalStatusPresentation(selectedAlarm).color">{{ externalStatusPresentation(selectedAlarm).label }}</dd>
          </dl>
        </div>
        <div class="detail-section">
          <h3>事件发生时位置</h3>
          <EventLocation :event="selectedAlarm" />
        </div>
        <div v-if="eventVideoSupported(db, selectedAlarm)" class="detail-section">
          <h3>现场视频</h3>
          <VideoFrame :person-id="selectedAlarm.personId" preview /><a class="text-link" :href="'#/single/' + selectedAlarm.personId">单路监看</a>
        </div>
        <div class="form-actions">
          <a :class="['btn', 'wide', sosSelected ? 'danger sos-action' : 'primary']" :href="'#/event/' + selectedAlarm.id">{{ sosSelected ? "立即响应 SOS" : "去核验" }}</a>
        </div>
        <p class="note"><AppIcon :name="selectedAlarm.verification ? 'checkbox-circle-fill' : 'information-line'" />本平台核验 · {{ selectedAlarm.verification ? "核验记录已提交" : "核验记录未提交" }}</p>
      </template>
      <AppEmpty v-else />
    </AppPanel>
  </div>
</template>

<style scoped>
.alarm-filters.filters > .field { flex: 1 1 142px; min-width: 132px; }
.alarm-filters.filters > .alarm-dates { flex: 1.6 1 358px; min-width: 350px; }
.alarm-dates-inputs { display: grid; grid-template-columns: 1fr auto 1fr; align-items: center; gap: 8px; width: 100%; }
.alarm-dates-inputs > span { color: var(--theme-muted); }
.alarm-dates-inputs :deep(.ui-date) { width: 100%; min-width: 0; }
</style>
