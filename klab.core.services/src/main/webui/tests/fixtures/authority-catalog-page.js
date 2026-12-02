import { h } from "vue";

export default {
  props: ["context", "provider", "binding"],
  emits: ["search"],
  setup(props, { emit }) {
    return () => h("button", { onClick: () => emit("search", props.provider.codelists[0]) },
      "Find classes in " + props.binding.localId);
  },
};
