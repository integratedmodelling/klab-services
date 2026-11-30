<script setup lang="ts">
import {computed} from "vue";
import {resolveExtension} from "../services/extensions";
import type {DashboardContext, FullPageComponent} from "../types";
import AuthenticationDialog from "./AuthenticationDialog.vue";

const props = defineProps<{ page: FullPageComponent; context: DashboardContext; embedded?: boolean }>();
const implementation = computed(() =>
    resolveExtension(props.page.component, props.context.config),
);
const authenticationRequired = computed(
    () => props.page.requiresAuthentication && !props.context.auth.authenticated,
);
</script>

<template>
  <main :class="embedded ? 'embedded-page' : 'full-page-main'">
    <header v-if="!embedded" class="full-page-heading">
      <div>
        <h1>{{ page.title }}</h1>
        <p>{{ page.description }}</p>
      </div>
      <q-btn flat no-caps icon="arrow_back" label="Dashboard" href="./"/>
    </header>

    <section v-if="page.requiresAuthentication && !context.auth.ready" class="full-page-loading">
      <q-spinner-orbit color="primary" size="48px"/>
      <span>Checking your k.LAB network session…</span>
    </section>
    <section v-else-if="authenticationRequired" class="full-page-locked" aria-hidden="true">
      <q-icon name="lock" size="48px"/>
    </section>
    <component
        :is="implementation"
        v-else-if="implementation"
        :context="context"
        v-bind="embedded ? { embedded: true } : {}"
        :class="{ 'full-page-component': !embedded }"
    />
    <q-banner v-else rounded class="error-banner">
      Component <code>{{ page.component }}</code> was configured but was not included in this UI
      build.
    </q-banner>

    <AuthenticationDialog
        :visible="authenticationRequired && context.auth.ready"
        :auth="context.auth"
        :page="page"
    />
  </main>
</template>
