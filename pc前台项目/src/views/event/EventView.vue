<script setup>
import { workBusinessEnabled, eventSource } from '@/lib/work-business';
import { computed, ref, watch, watchEffect } from "vue";
import { useFieldErrors } from "@ui-spec/useFieldErrors";
import { useRoute } from "vue-router";
import AppButton from "@/components/ui/AppButton.vue";
import AppField from "@/components/ui/AppField.vue";
import AppIcon from "@/components/ui/AppIcon.vue";
import AppPanel from "@/components/ui/AppPanel.vue";
import AppSelect from "@/components/ui/AppSelect.vue";
import AppStatus from "@/components/ui/AppStatus.vue";
import AppTag from "@/components/ui/AppTag.vue";
import AppTextarea from "@/components/ui/AppTextarea.vue";
import MissingRecord from "@/components/layout/MissingRecord.vue";
import PageHeading from "@/components/layout/PageHeading.vue";
import DeviceStrip from "@/components/domain/DeviceStrip.vue";
import EventLocation from "@/components/domain/EventLocation.vue";
import MediaImage from "@/components/domain/MediaImage.vue";
import VideoFrame from "@/components/domain/VideoFrame.vue";
import EventMediaActions from "./EventMediaActions.vue";
import EventMediaPreview from "./EventMediaPreview.vue";
import { db } from "@/mock/runtime";
import { session } from "@/stores/session";
import { materials, personName, revision, statusColor } from "@/lib/queries";
import { go } from "@/lib/actions";
import { blobPut } from "@/lib/files";
import { openModal } from "@/stores/modal";
import { toast } from "@/stores/notify";
import { externalStatusPresentation, hasExternalSource } from '@/lib/external-status';
import { eventVideoSupported } from '@/lib/person-equipment';
import { formatBeijingDateTime } from '@/lib/date-time';
import { alarmStamp } from '@/lib/alarm-list';

const workEnabled = computed(() => { revision(); return workBusinessEnabled(db); });
const route = useRoute();
const formError = ref("");
const busy = ref(false);
const observation = ref("");
const observationError = ref(''), photoError = ref('');
watch(observation, () => { observationError.value = ''; });
const conclusionOptions = [["", "请选择"], "设备通信异常", "需现场处理", "暂无法确认"];
const emptyForm = { conclusion: "", situation: "", measures: "" };

const eventRecord = computed(() => {
  revision();
  const raw = route.params.id;
  const id = (Array.isArray(raw) ? raw[0] : raw) || session.event;
  const item = db.event(id);
  if (!item || item.station !== session.station) return null;
  return item;
});

const verified = computed(() => {
  revision();
  return !!eventRecord.value?.verification;
});

const relatedWork = computed(() => {
  revision();
  return eventRecord.value ? db.work(eventRecord.value.workId) : null;
});

const isSos = computed(() => eventRecord.value?.type === "人员求助");

const eventMedia = computed(() => {
  revision();
  if (!eventRecord.value) return [];
  return materials().filter((item) => item.eventId === eventRecord.value.id);
});

watchEffect(() => {
  const item = eventRecord.value;
  if (!item) return;
  const current = session.formDrafts[item.id];
  if (current && typeof current === "object") { if (current.expectedVersion == null) current.expectedVersion = -1; return; }
  const source = item.verification || item.draft || {};
  session.formDrafts[item.id] = {
    expectedVersion: item.version,
    conclusion: source.conclusion || "",
    situation: source.situation || "",
    measures: source.measures || "",
  };
});

const form = computed(() => {
  revision();
  const item = eventRecord.value;
  if (!item) return emptyForm;
  return item.verification || session.formDrafts[item.id] || emptyForm;
});
const { formRef, errors, validate } = useFieldErrors(() => ({ ...form.value }));
function validateVerification(submit) {
  return validate({
    conclusion: submit && !form.value.conclusion ? '请选择核验结论' : '',
    situation: submit && !String(form.value.situation || '').trim() ? '请填写现场情况' : String(form.value.situation || '').length > 500 ? '现场情况最多500字' : '',
    measures: String(form.value.measures || '').length > 500 ? '采取措施最多500字' : '',
  });
}

watch(
  () => route.params.id,
  () => {
    formError.value = "";
    errors.value = {}; photoError.value = ''; observationError.value = '';
  },
);

function loadLatestDraft() { if (eventRecord.value) { delete session.formDrafts[eventRecord.value.id]; formError.value = ""; } }

async function appendObservation() {
  if (busy.value) return;
  observationError.value = '';
  if (!observation.value.trim()) { observationError.value = '请填写现场补充情况'; return; }
  busy.value = true;
  try { await db.observe(eventRecord.value.id, { situation: observation.value }); observation.value = ""; toast("现场补充已保存"); }
  catch (error) { observationError.value = error.message; } finally { busy.value = false; }
}

function formValues() {
  const source = form.value || {};
  return {
    expectedVersion: source.expectedVersion,
    conclusion: source.conclusion || "",
    situation: source.situation || "",
    measures: source.measures || "",
  };
}

async function submitVerify() {
  const item = eventRecord.value;
  if (!item || item.verification || busy.value) return;
  formError.value = '';
  if (!validateVerification(true)) return;
  busy.value = true;
  try {
    await db.verify(item.id, formValues(), true);
    delete session.formDrafts[item.id];
    formError.value = "";
    toast("核验记录已提交");
  } catch (error) {
    formError.value = error.message || String(error);
  } finally { busy.value = false; }
}

async function saveDraft() {
  const item = eventRecord.value;
  if (!item || item.verification || busy.value) return;
  formError.value = '';
  if (!validateVerification(false)) return;
  busy.value = true;
  try {
    const values = formValues();
    const saved = await db.verify(item.id, values, false);
    session.formDrafts[item.id] = { ...values, expectedVersion: saved.version };
    formError.value = "";
    toast("核验草稿已保存");
  } catch (error) {
    formError.value = error.message || "操作失败";
  } finally { busy.value = false; }
}

async function uploadPhoto(event) {
  const input = event.target;
  const file = input.files && input.files[0];
  const eventId = eventRecord.value?.id;
  if (!file || !eventId || busy.value) return;
  photoError.value = '';
  const version = eventRecord.value.version;
  busy.value = true;
  try {
    if (!["image/png", "image/jpeg"].includes(file.type)) throw Error("仅支持 JPG、PNG 图片");
    if (file.size > 10 * 1024 * 1024) throw Error("图片不能超过 10MB");
    const blobId = "upload-" + crypto.randomUUID();
    await blobPut(blobId, file);
    const saved = await db.addEventPhoto(eventId, blobId, file.name, version);
    if (session.formDrafts[eventId]?.expectedVersion === version) session.formDrafts[eventId].expectedVersion = saved.version;
    toast("核验照片已保存");
  } catch (error) {
    photoError.value = error.message || "操作失败";
  } finally {
    input.value = "";
    busy.value = false;
  }
}

function previewMedia(media) {
  if (!media) {
    toast("资料不存在", true);
    return;
  }
  openModal({
    title: media.title,
    wide: true,
    view: EventMediaPreview,
    props: { media },
    footer: EventMediaActions,
  });
}

function openMaterials() {
  const item = eventRecord.value;
  if (!item) return;
  session.filters.materials = { personId: item.personId, eventId: item.id };
  session.mediaTab = "all";
  session.media = db.state.media.find((media) => media.eventId === item.id)?.id || "";
  go("materials");
}
</script>

<template>
  <MissingRecord v-if="!eventRecord" />
  <template v-else>
    <PageHeading title="事件核验详情">
      <template #actions>
        <a v-if="isSos" class="btn danger" :href="'#/sos?eventId=' + eventRecord.id"><AppIcon name="alarm-warning-line" /> SOS协同</a>
        <a class="btn" href="#/alarms"><AppIcon name="arrow-left-line" /> 返回列表</a>
      </template>
    </PageHeading>
    <div class="grid cols-2">
      <div class="stack">
        <div class="panel event-banner">
          <AppIcon name="alarm-warning-line" color="yellow" />
          <h1>{{ eventRecord.title }}</h1>
          <AppTag :color="statusColor(eventRecord.status)">{{ eventRecord.status }}</AppTag>
          <small>{{ eventRecord.snapshot?.personName || '未关联人员' }} · {{ eventRecord.deviceId }} · {{ alarmStamp(eventRecord) }}</small>
        </div>
        <AppPanel title="事件关联信息">
          <div class="grid equal" :style="workEnabled ? undefined : { gridTemplateColumns: '1fr' }">
            <dl class="info compact">
              <dt>上报来源</dt><dd>{{ eventSource(eventRecord, db.device(eventRecord.deviceId)) }} · {{ eventRecord.deviceId || "未关联设备" }}</dd><dt>位置说明</dt><dd>{{ eventRecord.locationDescription || "暂无有效位置说明" }}</dd>
              <template v-if="eventRecord.source === 'PLATFORM_GEOFENCE'">
                <dt>关联围栏</dt><dd>{{ eventRecord.fenceName }}</dd>
                <dt>进出方向</dt><dd>{{ eventRecord.fenceDirection }}</dd>
              </template>
              <template v-if="workEnabled">
              <dt>关联作业</dt>
              <dd>{{ eventRecord.snapshot.workName }}</dd>
              <dt>作业编号</dt>
              <dd>{{ eventRecord.workId || "—" }}（只读）</dd>
              </template>
              <dt>告警认领人</dt><dd>{{ eventRecord.claimedByName || '待认领' }}</dd>
              <dt>核验人</dt><dd>{{ eventRecord.verification?.actorName || '尚未核验' }}</dd>
            </dl>
            <dl v-if="workEnabled" class="info compact">
              <dt>事发作业监护人</dt>
              <dd>{{ eventRecord.snapshot?.supervisorName || '历史未记录' }}</dd>
              <dt>事发作业负责人</dt>
              <dd>{{ eventRecord.snapshot?.leaderName || '历史未记录' }}</dd>
            </dl>
          </div>
        </AppPanel>
        <AppPanel title="事件发生时位置"><EventLocation :event="eventRecord" /></AppPanel>
        <div class="grid equal evidence">
          <AppPanel title="现场影像证据">
            <div v-if="eventMedia[0]" class="media-preview-wrap" data-action="preview-media" :data-id="eventMedia[0].id" style="cursor:pointer" @click="previewMedia(eventMedia[0])">
              <MediaImage :media="eventMedia[0]" />
              <span class="video-label">非实时</span>
            </div>
            <AppStatus v-else>暂无本事件的影像证据</AppStatus>
          </AppPanel>
          <AppPanel title="关联装备当前状态">
            <DeviceStrip v-if="eventRecord.personId" :person-id="eventRecord.personId" large />
            <AppStatus v-else>设备 {{ eventRecord.deviceId || '编号未提供' }} 未关联人员，仍可处理此事件。</AppStatus>
            <div v-if="eventRecord.type === '设备通信' || eventRecord.type === '安全带挂接'" class="detail-section">
              <AppStatus color="yellow">当前挂接状态见装备信息；事发状态以事件记录为准</AppStatus>
              <p class="note">安全带连接中断不等于挂接违规，需现场核验确认。</p>
            </div>
          </AppPanel>
        </div>
        <AppPanel v-if="eventVideoSupported(db, eventRecord)" title="当前现场视频">
          <p class="note">当前领用安全帽的现场画面，不作为事件发生时的影像证据。</p>
          <VideoFrame :person-id="eventRecord.personId" preview />
        </AppPanel>
        <div class="grid equal">
          <AppPanel title="处置时间线">
            <div class="timeline">
              <div v-for="(entry, index) in eventRecord.timeline" :key="index" class="timeline-item"><time>{{ formatBeijingDateTime(entry.time) === '—' ? entry.time : formatBeijingDateTime(entry.time) }}</time>{{ entry.actorName ? entry.actorName + " · " : "" }}{{ entry.text }}</div>
              <div class="timeline-item">{{ verified ? "核验记录已提交" : "核验记录尚未提交" }}</div>
            </div>
          </AppPanel>
          <AppPanel title="相关资料">
            <div class="grid equal">
              <div v-for="item in eventMedia" :key="item.id" data-action="preview-media" :data-id="item.id" style="cursor:pointer" @click="previewMedia(item)">
                <MediaImage :media="item" />
                <small>{{ item.title }}</small>
              </div>
            </div>
            <div class="form-actions">
              <AppButton icon="folder-line" @click="openMaterials">查看原始资料</AppButton>
            </div>
          </AppPanel>
        </div>
      </div>
      <div class="stack">
        <AppPanel title="员工现场补充记录">
          <div v-for="record in eventRecord.observations || []" :key="record.id" class="detail-section">
            <small>{{ record.actorName }} · {{ formatBeijingDateTime(record.createdAt) }}</small><p>{{ record.situation }}</p>
            <div class="grid equal"><template v-for="photoId in record.photoIds || []" :key="photoId"><MediaImage v-if="eventMedia.find(m => m.blobId === photoId)" :media="eventMedia.find(m => m.blobId === photoId)" /></template></div>
          </div>
          <AppStatus v-if="!eventRecord.observations?.length">暂无现场补充</AppStatus>
          <div v-if="!verified && eventRecord.permissions?.['events:observe']" class="form-stack"><AppField label="现场补充" :error="observationError"><AppTextarea v-model="observation" maxlength="500" placeholder="补充现场情况，独立留痕，不代替最终核验" /></AppField><AppButton :disabled="busy || !observation.trim()" @click="appendObservation">保存现场补充</AppButton></div>
        </AppPanel>
        <AppPanel :title="verified ? '已提交核验结果' : '填写核验结果'">
          <form ref="formRef" novalidate class="form-stack" :class="{ 'verification-submitted': verified }" data-form="verify" :data-id="eventRecord.id" @submit.prevent="submitVerify">
            <AppField data-field="conclusion" :error="errors.conclusion">
              <template #label>核验结论 <span class="red">*</span></template>
              <AppSelect v-model="form.conclusion" name="conclusion" :options="conclusionOptions" :disabled="verified || busy || !eventRecord.permissions?.['events:verify']" />
            </AppField>
            <AppField data-field="situation" :error="errors.situation">
              <template #label>现场情况 <span class="red">*</span></template>
              <AppTextarea v-model="form.situation" name="situation" maxlength="500" placeholder="请描述现场核验情况" :readonly="verified || busy || !eventRecord.permissions?.['events:verify']" />
              <template #hint><span class="char-count">{{ String(form.situation || "").length }}/500</span></template>
            </AppField>
            <AppField label="采取措施" data-field="measures" :error="errors.measures">
              <AppTextarea v-model="form.measures" name="measures" maxlength="500" placeholder="填写安排与责任人" :readonly="verified || busy || !eventRecord.permissions?.['events:verify']" />
              <template #hint><span class="char-count">{{ String(form.measures || "").length }}/500</span></template>
            </AppField>
            <template v-if="!verified && eventRecord.permissions?.['events:verify']">
              <AppField label="核验照片" :error="photoError">
                <label class="upload-area">
                  <AppIcon name="camera-fill" />添加现场照片<small>支持 JPG、PNG，单张不超过 10MB</small>
                  <input type="file" accept="image/png,image/jpeg" :data-upload-event="eventRecord.id" aria-label="添加现场照片" @change="uploadPhoto" />
                </label>
              </AppField>
              <div class="form-actions">
                <AppButton type="button" :disabled="busy" @click="saveDraft">保存草稿</AppButton>
                <AppButton type="submit" tone="primary" :disabled="busy">提交核验记录</AppButton>
              </div>
            </template>
            <div v-else-if="verified" class="warning-box">
              <p><AppIcon name="checkbox-circle-line" /> {{ formatBeijingDateTime(eventRecord.verification.submittedAt) }}　{{ eventRecord.verification.actorName || "历史核验人" }}已提交</p>
            </div>
            <AppButton v-if="!verified && form.expectedVersion !== eventRecord.version" :disabled="busy" @click="loadLatestDraft">载入最新核验草稿（替换当前填写）</AppButton>
            <p v-if="formError" class="form-error" role="alert">{{ formError }}</p>
            <p v-else class="form-error" role="alert"></p>
          </form>
        </AppPanel>
        <AppPanel v-if="workEnabled && hasExternalSource(eventRecord)" title="原安监系统">
          <dl class="info compact">
            <dt><AppIcon name="lock-fill" /> {{ eventRecord.externalId || '外部关联记录' }}</dt>
            <dd :class="externalStatusPresentation(eventRecord).color">状态：{{ externalStatusPresentation(eventRecord).label }}</dd>
            <dt>本平台核验记录</dt>
            <dd>{{ verified ? "已提交" : "未提交" }}</dd>
          </dl>
          <p class="note"><AppIcon name="information-line" />平台已核验仅表示记录完成，不代表外部设备告警已解除；原系统状态只读。</p>
        </AppPanel>
      </div>
    </div>
  </template>
</template>

<style scoped>
form.verification-submitted[data-form="verify"] :deep(textarea[readonly]),
form.verification-submitted[data-form="verify"] :deep(.ui-select-trigger:disabled) {
  color: var(--theme-text);
  opacity: 1;
}
</style>
