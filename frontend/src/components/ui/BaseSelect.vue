<script setup>
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'

const props = defineProps({
  modelValue: { type: [String, Number], default: '' },
  options: { type: Array, default: () => [] },
  id: { type: String, default: '' },
  ariaLabel: { type: String, default: '' },
  placeholder: { type: String, default: '请选择' },
  disabled: { type: Boolean, default: false },
  compact: { type: Boolean, default: false },
})

const emit = defineEmits(['update:modelValue', 'change'])

const uid = Math.random().toString(36).slice(2, 10)
const rootRef = ref(null)
const triggerRef = ref(null)
const nativeRef = ref(null)
const menuRef = ref(null)
const open = ref(false)
const activeIndex = ref(-1)
const menuStyle = ref({ left: '0px', top: '0px', width: '0px' })

const menuId = computed(() => (props.id ? `${props.id}-menu` : `ui-select-${uid}-menu`))

const normalizedOptions = computed(() => (Array.isArray(props.options) ? props.options : []))

function valuesEqual(a, b) {
  if (a === b) return true
  if (a === null || a === undefined || b === null || b === undefined) return false
  return String(a) === String(b)
}

function optionKey(option, index) {
  const value = option && option.value !== undefined && option.value !== null ? String(option.value) : ''
  return `${index}:${value}`
}

function optionId(index) {
  return `${menuId.value}-option-${index}`
}

const selectedIndex = computed(() => {
  const list = normalizedOptions.value
  if (!list.length) return -1
  return list.findIndex((option) => option && valuesEqual(option.value, props.modelValue))
})

const selectedOption = computed(() => {
  if (selectedIndex.value < 0) return null
  return normalizedOptions.value[selectedIndex.value] || null
})

const isPlaceholder = computed(() => {
  if (props.modelValue === '' || props.modelValue === null || props.modelValue === undefined) return true
  return !selectedOption.value
})

const displayLabel = computed(() => {
  if (isPlaceholder.value) return props.placeholder
  const label = selectedOption.value.label
  if (label === null || label === undefined) return String(selectedOption.value.value)
  return String(label)
})

const nativeValue = computed(() => {
  if (props.modelValue === null || props.modelValue === undefined) return ''
  return props.modelValue
})

const activeDescendant = computed(() => {
  if (!open.value) return undefined
  const option = normalizedOptions.value[activeIndex.value]
  if (!option || option.disabled) return undefined
  return optionId(activeIndex.value)
})

function getEnabledIndex(start, step) {
  const list = normalizedOptions.value
  const count = list.length
  if (!count) return -1
  let index = start
  for (let i = 0; i < count; i += 1) {
    if (index < 0) index = count - 1
    if (index >= count) index = 0
    const option = list[index]
    if (option && !option.disabled) return index
    index += step
  }
  return -1
}

function updatePosition() {
  const trigger = triggerRef.value
  if (!trigger) return
  const rect = trigger.getBoundingClientRect()
  const margin = 8
  const gap = 4
  const viewportW = window.innerWidth || document.documentElement.clientWidth || 0
  const viewportH = window.innerHeight || document.documentElement.clientHeight || 0
  const menu = menuRef.value
  const menuHeight = menu ? menu.offsetHeight : 0

  let width = Math.max(rect.width, 0)
  const maxWidth = Math.max(viewportW - margin * 2, 0)
  if (maxWidth > 0 && width > maxWidth) width = maxWidth

  let left = rect.left
  if (viewportW > 0 && left + width > viewportW - margin) {
    left = viewportW - margin - width
  }
  if (left < margin) left = margin

  let top = rect.bottom + gap
  if (menuHeight > 0 && viewportH > 0) {
    const spaceBelow = viewportH - margin - (rect.bottom + gap)
    const spaceAbove = rect.top - gap - margin
    if (spaceBelow < menuHeight && spaceAbove >= menuHeight) {
      top = rect.top - gap - menuHeight
    } else if (spaceBelow < menuHeight && spaceAbove > spaceBelow) {
      top = rect.top - gap - menuHeight
    }
    if (top + menuHeight > viewportH - margin) {
      top = viewportH - margin - menuHeight
    }
    if (top < margin) top = margin
  }

  menuStyle.value = {
    left: `${Math.round(left)}px`,
    top: `${Math.round(top)}px`,
    width: `${Math.round(width)}px`,
  }
}

function scrollActiveIntoView() {
  if (activeIndex.value < 0) return
  const menu = menuRef.value
  if (!menu) return
  const option = menu.querySelector(`#${cssEscape(optionId(activeIndex.value))}`)
  if (option && typeof option.scrollIntoView === 'function') {
    option.scrollIntoView({ block: 'nearest' })
  }
}

function cssEscape(value) {
  if (window.CSS && typeof window.CSS.escape === 'function') return window.CSS.escape(value)
  return String(value).replace(/[^a-zA-Z0-9_-]/g, '\\$&')
}

function openMenu(initialIndex) {
  if (props.disabled || open.value) return
  open.value = true
  const list = normalizedOptions.value
  const preferred =
    typeof initialIndex === 'number' && initialIndex >= 0 && initialIndex < list.length
      ? initialIndex
      : selectedIndex.value
  if (preferred >= 0 && list[preferred] && !list[preferred].disabled) {
    activeIndex.value = preferred
  } else {
    activeIndex.value = getEnabledIndex(0, 1)
  }
  nextTick(() => {
    updatePosition()
    scrollActiveIntoView()
  })
}

function closeMenu(restoreFocus = false) {
  if (!open.value) return
  open.value = false
  if (restoreFocus) {
    nextTick(() => {
      if (triggerRef.value) triggerRef.value.focus()
    })
  }
}

function toggleMenu() {
  if (props.disabled) return
  if (open.value) closeMenu()
  else openMenu()
}

function syncNativeSelect(value) {
  const native = nativeRef.value
  if (!native) return
  const nextValue = value === null || value === undefined ? '' : String(value)
  native.value = nextValue
  native.dispatchEvent(new Event('change', { bubbles: true }))
}

function selectOption(index, restoreFocus = true) {
  const option = normalizedOptions.value[index]
  if (!option || option.disabled) return
  const value = option.value
  syncNativeSelect(value)
  emit('update:modelValue', value)
  emit('change', value)
  activeIndex.value = index
  closeMenu(restoreFocus)
}

function onTriggerKeydown(event) {
  const key = event.key
  if (key === 'ArrowDown') {
    event.preventDefault()
    if (!open.value) {
      openMenu(selectedIndex.value)
      return
    }
    const start = activeIndex.value < 0 ? 0 : activeIndex.value + 1
    const next = getEnabledIndex(start, 1)
    if (next >= 0) {
      activeIndex.value = next
      scrollActiveIntoView()
    }
    return
  }
  if (key === 'ArrowUp') {
    event.preventDefault()
    if (!open.value) {
      const list = normalizedOptions.value
      openMenu(selectedIndex.value >= 0 ? selectedIndex.value : list.length - 1)
      return
    }
    const start = activeIndex.value < 0 ? normalizedOptions.value.length - 1 : activeIndex.value - 1
    const prev = getEnabledIndex(start, -1)
    if (prev >= 0) {
      activeIndex.value = prev
      scrollActiveIntoView()
    }
    return
  }
  if (key === 'Home') {
    if (!open.value) return
    event.preventDefault()
    const first = getEnabledIndex(0, 1)
    if (first >= 0) {
      activeIndex.value = first
      scrollActiveIntoView()
    }
    return
  }
  if (key === 'End') {
    if (!open.value) return
    event.preventDefault()
    const last = getEnabledIndex(normalizedOptions.value.length - 1, -1)
    if (last >= 0) {
      activeIndex.value = last
      scrollActiveIntoView()
    }
    return
  }
  if (key === 'Enter' || key === ' ' || key === 'Spacebar') {
    event.preventDefault()
    if (!open.value) {
      openMenu()
      return
    }
    if (activeIndex.value >= 0) selectOption(activeIndex.value)
    else closeMenu(true)
    return
  }
  if (key === 'Escape') {
    if (open.value) {
      event.preventDefault()
      event.stopPropagation()
      closeMenu(true)
    }
    return
  }
  if (key === 'Tab') {
    if (open.value) closeMenu(false)
  }
}

function onDocumentMousedown(event) {
  if (!open.value) return
  const target = event.target
  if (rootRef.value && rootRef.value.contains(target)) return
  if (menuRef.value && menuRef.value.contains(target)) return
  closeMenu()
}

function onDocumentKeydown(event) {
  if (!open.value) return
  if (event.key === 'Escape') {
    event.preventDefault()
    closeMenu(true)
  }
}

function onWindowResize() {
  if (open.value) closeMenu()
}

function onWindowScroll(event) {
  if (!open.value) return
  const target = event.target
  if (menuRef.value && (target === menuRef.value || menuRef.value.contains(target))) return
  closeMenu()
}

function bindGlobalListeners() {
  document.addEventListener('mousedown', onDocumentMousedown, true)
  document.addEventListener('keydown', onDocumentKeydown)
  window.addEventListener('resize', onWindowResize)
  window.addEventListener('scroll', onWindowScroll, true)
}

function unbindGlobalListeners() {
  document.removeEventListener('mousedown', onDocumentMousedown, true)
  document.removeEventListener('keydown', onDocumentKeydown)
  window.removeEventListener('resize', onWindowResize)
  window.removeEventListener('scroll', onWindowScroll, true)
}

watch(open, (isOpen) => {
  if (isOpen) {
    bindGlobalListeners()
    nextTick(updatePosition)
  } else {
    unbindGlobalListeners()
  }
})

watch(
  () => props.options,
  () => {
    const list = normalizedOptions.value
    if (!open.value) {
      const index = selectedIndex.value
      activeIndex.value = index >= 0 && list[index] && !list[index].disabled ? index : -1
      return
    }
    if (activeIndex.value >= list.length || (list[activeIndex.value] && list[activeIndex.value].disabled)) {
      activeIndex.value = selectedIndex.value >= 0 ? selectedIndex.value : getEnabledIndex(0, 1)
    }
    nextTick(updatePosition)
  },
  { deep: true },
)

watch(
  () => props.modelValue,
  () => {
    const index = selectedIndex.value
    const list = normalizedOptions.value
    if (open.value) {
      activeIndex.value = index >= 0 && list[index] && !list[index].disabled ? index : getEnabledIndex(0, 1)
    } else {
      activeIndex.value = index >= 0 ? index : -1
    }
  },
)

onBeforeUnmount(() => {
  unbindGlobalListeners()
})
</script>

<template>
  <span
    ref="rootRef"
    class="ui-select"
    :class="{ 'ui-select--compact': compact, 'is-disabled': disabled, 'is-open': open }"
  >
    <select
      ref="nativeRef"
      class="ui-select-native"
      :id="id || undefined"
      tabindex="-1"
      aria-hidden="true"
      :value="nativeValue"
      :disabled="disabled"
    >
      <option
        v-for="(option, index) in normalizedOptions"
        :key="optionKey(option, index)"
        :value="option ? option.value : ''"
        :disabled="option ? option.disabled : false"
      >
        {{ option ? option.label : '' }}
      </option>
    </select>

    <button
      ref="triggerRef"
      type="button"
      class="ui-select-trigger"
      role="combobox"
      aria-haspopup="listbox"
      :aria-expanded="open ? 'true' : 'false'"
      :aria-controls="menuId"
      :aria-label="ariaLabel || undefined"
      :aria-activedescendant="activeDescendant"
      :disabled="disabled"
      @click="toggleMenu"
      @keydown="onTriggerKeydown"
    >
      <span class="ui-select-value" :class="{ 'is-placeholder': isPlaceholder }">{{ displayLabel }}</span>
      <svg
        class="ui-select-chevron"
        viewBox="0 0 16 16"
        width="16"
        height="16"
        aria-hidden="true"
        focusable="false"
      >
        <path
          d="M4 6l4 4 4-4"
          fill="none"
          stroke="currentColor"
          stroke-width="1.6"
          stroke-linecap="round"
          stroke-linejoin="round"
        />
      </svg>
    </button>

    <Teleport to="body">
      <Transition name="ui-select-pop">
        <ul
          v-if="open"
          ref="menuRef"
          class="ui-select-menu"
          role="listbox"
          :id="menuId"
          :aria-label="ariaLabel || undefined"
          :style="menuStyle"
          @mousedown.prevent
        >
          <li
            v-for="(option, index) in normalizedOptions"
            :id="optionId(index)"
            :key="optionKey(option, index)"
            class="ui-select-option"
            :class="{
              'is-selected': valuesEqual(option ? option.value : null, modelValue),
              'is-active': index === activeIndex,
              'is-disabled': option ? option.disabled : false,
            }"
            role="option"
            :aria-selected="valuesEqual(option ? option.value : null, modelValue) ? 'true' : 'false'"
            :aria-disabled="option && option.disabled ? 'true' : undefined"
            @click="selectOption(index)"
          >
            <span class="ui-select-option-label">{{ option ? option.label : '' }}</span>
          </li>
        </ul>
      </Transition>
    </Teleport>
  </span>
</template>

<style scoped>
.ui-select {
  width: 100%;
}
</style>
