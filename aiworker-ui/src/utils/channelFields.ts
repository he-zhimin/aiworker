import { translate } from '@/i18n'
import { CHANNEL_FIELD_DEFS, type ChannelFieldDef } from '@/types'

/** Resolve CHANNEL_FIELD_DEFS' i18n keys into display-ready field defs. */
export function resolveChannelFields(channelType: string): ChannelFieldDef[] {
  return (CHANNEL_FIELD_DEFS[channelType] || []).map((f) => ({
    key: f.key,
    label: translate(f.labelKey),
    placeholder: f.placeholderKey ? translate(f.placeholderKey) : (f.placeholder ?? ''),
    required: f.required,
    sensitive: f.sensitive,
    readOnly: f.readOnly,
    tooltip: f.tooltipKey ? translate(f.tooltipKey) : undefined,
    type: f.type,
    options: f.options?.map((o) => ({ label: translate(o.labelKey), value: o.value })),
    defaultValue: f.defaultValue,
    showIf: f.showIf,
  }))
}