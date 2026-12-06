import { h, ref } from "vue";

export default {
  props: ["context", "provider", "binding"],
  emits: ["search"],
  setup(props, { emit }) {
    const filter = ref("");
    return () => h("div", [
      h("label", ["Catalog filter", h("input", { value: filter.value, onInput: event => { filter.value = event.target.value; } })]),
      h("button", { onClick: () => emit("search", props.provider.codelists[0]) }, "Find classes in " + props.binding.localId),
    ]);
  },
};
