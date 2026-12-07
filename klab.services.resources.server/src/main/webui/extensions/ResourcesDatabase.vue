<script setup lang="ts">
import { onMounted, reactive, ref } from "vue";
import type { DashboardContext } from "@klab-dashboard/types";

type Backend = "nitrite" | "mongo";
interface Backup {
  name: string;
  size: number;
  modifiedAt: number;
}
interface DatabaseStatus {
  activeBackend: Backend;
  configuredBackend: Backend;
  mongoDatabase?: string;
  backupDirectory: string;
  intervalMinutes: number;
  backupsToKeep: number;
  backupKeyAvailable: boolean;
  restartRequired: boolean;
  pendingRestore?: string;
  maintenanceError?: string;
  backupError?: string;
  backups: Backup[];
}

const props = defineProps<{ context: DashboardContext }>();
const endpoint = "api/v1/admin/database";
const status = ref<DatabaseStatus>();
const busy = ref("");
const error = ref("");
const notice = ref("");
const selected = ref<Backup>();
const confirmRestore = ref(false);
const form = reactive({
  backend: "nitrite" as Backend,
  mongoUri: "",
  mongoDatabase: "",
  backupDirectory: "",
  intervalMinutes: 0,
  backupsToKeep: 7,
});
const choices = [
  { label: "Embedded Nitrite", value: "nitrite" },
  { label: "MongoDB", value: "mongo" },
];
const formatDate = new Intl.DateTimeFormat(undefined, { dateStyle: "medium", timeStyle: "short" });
const formatSize = new Intl.NumberFormat(undefined, { maximumFractionDigits: 1 });
const backendLabel = (backend: Backend) => backend === "mongo" ? "MongoDB" : "Embedded Nitrite";

function accept(value: DatabaseStatus, updateForm = false) {
  status.value = value;
  if (!updateForm) return;
  Object.assign(form, {
    backend: value.configuredBackend,
    mongoUri: "",
    mongoDatabase: value.mongoDatabase ?? "",
    backupDirectory: value.backupDirectory,
    intervalMinutes: value.intervalMinutes,
    backupsToKeep: value.backupsToKeep,
  });
}

async function operation(label: string, action: () => Promise<void>) {
  if (busy.value) return;
  busy.value = label;
  error.value = "";
  notice.value = "";
  try {
    await action();
  } catch (reason) {
    const message = reason instanceof Error ? reason.message : String(reason);
    error.value = message.startsWith("403")
      ? "Service administrator access is required."
      : message.includes(" · ") ? message.slice(message.indexOf(" · ") + 3) : "The database request failed. Try again.";
  } finally {
    busy.value = "";
  }
}

function request<T>(path: string, method = "GET", data?: unknown) {
  return props.context.api.request<T>(endpoint + path, {
    method,
    cache: "no-store",
    includeProblemDetail: [400, 503],
    ...(data === undefined ? {} : {
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(data),
    }),
  });
}

function reload() {
  return operation("load", async () => accept(await request<DatabaseStatus>(""), true));
}

function save() {
  return operation("save", async () => {
    const value = await request<DatabaseStatus>("", "PUT", {
      ...form,
      intervalMinutes: Number(form.intervalMinutes),
      backupsToKeep: Number(form.backupsToKeep),
    });
    accept(value, true);
    notice.value = "Database settings saved.";
  });
}

function backup() {
  return operation("backup", async () => {
    await request<Backup>("/backup", "POST");
    notice.value = "Encrypted backup created.";
    accept(await request<DatabaseStatus>(""));
  });
}

function selectBackup(backup: Backup) {
  selected.value = backup;
  confirmRestore.value = true;
}

function restore() {
  if (!selected.value) return;
  const name = selected.value.name;
  confirmRestore.value = false;
  return operation("restore", async () => {
    accept(await request<DatabaseStatus>("/restore", "POST", { backup: name }));
    notice.value = "Restore queued for the next service restart.";
  });
}

function cancelRestore() {
  return operation("cancel", async () => {
    accept(await request<DatabaseStatus>("/restore", "DELETE"));
    notice.value = "Queued restore cancelled.";
  });
}

onMounted(reload);
</script>

<template>
  <div class="database-settings">
    <div v-if="busy === 'load'" role="status" class="feedback">
      <q-spinner size="22px" /> Loading database settings…
    </div>
    <div v-if="error" class="feedback error" role="alert">
      <span>{{ error }}</span>
      <q-btn v-if="!status" flat no-caps label="Retry" @click="reload" />
    </div>
    <div v-if="notice" class="feedback" role="status">{{ notice }}</div>
    <template v-if="status">
      <div v-if="status.maintenanceError" class="feedback error" role="alert">{{ status.maintenanceError }}</div>
      <div v-if="status.restartRequired" class="feedback pending" role="status">
        <div>
          <strong>Restart required</strong>
          <div v-if="status.pendingRestore">An encrypted backup is queued for restore.</div>
          <div v-else>Resources will migrate its records to {{ backendLabel(status.configuredBackend) }}.</div>
        </div>
        <q-btn v-if="status.pendingRestore" flat no-caps label="Cancel restore" :disable="!!busy" @click="cancelRestore" />
      </div>

      <q-form class="settings-form" @submit="save">
        <section aria-labelledby="storage-heading">
          <h2 id="storage-heading">Storage</h2>
          <p>Active database <strong>{{ backendLabel(status.activeBackend) }}</strong></p>
          <div class="fields">
            <q-select v-model="form.backend" :options="choices" emit-value map-options outlined dense
                      label="Database backend" :disable="!!busy" />
            <template v-if="form.backend === 'mongo'">
              <q-input v-model="form.mongoDatabase" outlined dense label="MongoDB database"
                       :disable="!!busy" :rules="[value => !!value || 'Enter a database name']" hide-bottom-space />
              <q-input v-model="form.mongoUri" class="wide" type="password" outlined dense
                       autocomplete="new-password" label="MongoDB connection URI" :disable="!!busy"
                       :hint="status.mongoDatabase ? 'Leave empty to keep the saved connection URI.' : undefined" />
            </template>
          </div>
        </section>

        <section aria-labelledby="schedule-heading">
          <h2 id="schedule-heading">Backup settings</h2>
          <div class="fields">
            <q-input v-model="form.backupDirectory" class="wide" outlined dense label="Server backup directory"
                     :disable="!!busy" />
            <q-input v-model="form.intervalMinutes" type="number" outlined dense min="0" step="1"
                     label="Automatic backup interval (minutes)" hint="Use 0 to turn off automatic backups."
                     :disable="!!busy" />
            <q-input v-model="form.backupsToKeep" type="number" outlined dense min="1" max="10000" step="1"
                     label="Automatic backups to keep" :disable="!!busy" />
          </div>
          <q-btn type="submit" unelevated no-caps color="primary" label="Save settings"
                 :loading="busy === 'save'" :disable="!!busy && busy !== 'save'" />
        </section>
      </q-form>

      <section aria-labelledby="backups-heading">
        <div class="section-header">
          <h2 id="backups-heading">Backups</h2>
          <q-btn unelevated no-caps color="primary" label="Back up now"
                 :loading="busy === 'backup'" :disable="!status.backupKeyAvailable || (!!busy && busy !== 'backup')"
                 @click="backup" />
        </div>
        <p v-if="!status.backupKeyAvailable">
          Set <code>KLAB_RESOURCES_BACKUP_KEY</code> on the service and restart to enable backup and restore.
        </p>
        <div v-if="status.backupError" class="feedback error" role="alert">{{ status.backupError }}</div>
        <p v-if="!status.backups.length">No backups in the configured directory.</p>
        <ul v-else class="backup-list">
          <li v-for="item in status.backups" :key="item.name">
            <div class="backup-details">
              <strong>{{ formatDate.format(item.modifiedAt) }}</strong>
              <span>{{ item.name.startsWith("resources-auto-") ? "Automatic" : "Manual" }}
                · {{ formatSize.format(item.size / 1024) }} KiB</span>
              <small :title="item.name">{{ item.name }}</small>
            </div>
            <q-btn outline no-caps label="Restore"
                   :aria-label="'Restore backup from ' + formatDate.format(item.modifiedAt)"
                   :disable="!status.backupKeyAvailable || !!status.pendingRestore || !!busy"
                   @click="selectBackup(item)" />
          </li>
        </ul>
      </section>
    </template>

    <q-dialog v-model="confirmRestore" aria-labelledby="restore-heading">
      <q-card class="restore-card">
        <q-card-section>
          <h2 id="restore-heading">Restore this backup?</h2>
          <div v-if="selected" class="selected-backup">
            <strong>{{ formatDate.format(selected.modifiedAt) }}</strong>
            <code>{{ selected.name }}</code>
          </div>
          <p>The next restart will replace the Resources database, project configuration, managed files, and credential vault with this backup. Changes made after the backup will be lost.</p>
        </q-card-section>
        <q-card-actions align="right">
          <q-btn v-close-popup flat no-caps label="Cancel" autofocus />
          <q-btn unelevated no-caps color="negative" label="Queue restore" @click="restore" />
        </q-card-actions>
      </q-card>
    </q-dialog>
  </div>
</template>

<style scoped>
.database-settings { max-width: 860px; }
section { padding: 22px 0; border-top: 1px solid var(--q-separator-color, #84949b66); }
h2 { font-size: 1.24rem; font-weight: 650; line-height: 1.25; margin: 0 0 10px; }
p { margin: 0 0 14px; max-width: 68ch; }
.fields { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px; }
.wide { grid-column: 1 / -1; }
.settings-form .q-btn { margin-top: 18px; }
.feedback, .section-header, .backup-list li {
  display: flex; justify-content: space-between; align-items: center; gap: 12px;
}
.feedback { justify-content: flex-start; margin-bottom: 12px; padding: 10px 12px;
  border: 1px solid currentColor; border-radius: 6px; }
.feedback.pending { justify-content: space-between; }
.error { border-color: var(--q-negative); }
.backup-list { list-style: none; padding: 0; margin: 6px 0 0; }
.backup-list li { padding: 12px 0; border-bottom: 1px solid var(--q-separator-color, #84949b66); }
.backup-details { display: grid; gap: 2px; min-width: 0; font-variant-numeric: tabular-nums; }
.backup-details small { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.restore-card { width: min(460px, calc(100vw - 32px)); }
.selected-backup { display: grid; gap: 4px; margin-bottom: 14px; }
.selected-backup code { overflow-wrap: anywhere; }
@media (max-width: 580px) {
  .fields { grid-template-columns: 1fr; }
  .feedback { flex-wrap: wrap; }
}
</style>
