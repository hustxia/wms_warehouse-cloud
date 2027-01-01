<template>
  <el-select
    :value="value"
    :placeholder="placeholder"
    clearable
    filterable
    :disabled="disabled"
    :loading="!ready"
    style="width: 100%"
    @input="$emit('input', $event)"
  >
    <el-option
      v-for="opt in options"
      :key="opt.id"
      :label="opt.label"
      :value="opt.id"
    />
  </el-select>
</template>

<script>
/**
 * 主数据外键下拉选：替代原来手填数字 ID 的 el-input-number。
 * kind 取 warehouses / owners / skus / locations / zones / suppliers / customers / users，
 * 选项来自 $refOptions（GET /wms_master/ref-options 一次加载全局复用）。
 */
export default {
  name: 'RefSelect',
  props: {
    value: { type: [Number, String], default: undefined },
    kind: { type: String, required: true },
    placeholder: { type: String, default: '请选择' },
    disabled: { type: Boolean, default: false }
  },
  computed: {
    store() {
      return (this.$refOptions && this.$refOptions.data) || {}
    },
    ready() {
      return !!(this.$refOptions && this.$refOptions.loaded)
    },
    options() {
      return this.store[this.kind] || []
    }
  }
}
</script>
