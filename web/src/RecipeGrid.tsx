import { createContext, Fragment, useContext, useEffect, useMemo, useRef, useState } from 'react'
import type { ReactNode } from 'react'
import ItemIcon from './ItemIcon'
import { displayName } from './names'
import type { RegistrySnapshot, SnapshotRecipe } from './types'

type Recipe = Pick<SnapshotRecipe, 'type' | 'resultItem' | 'resultCount' | 'ingredients' | 'rawJson'>
type Slot = { options: string[]; count?: number } | null

export const RecipeAssets = createContext<{
  recipes: ReadonlyMap<string, SnapshotRecipe>
  tags: RegistrySnapshot['tags']
}>({ recipes: new Map(), tags: {} })

function object(value: unknown): Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
    ? value as Record<string, unknown> : {}
}

function options(value: unknown): string[] {
  if (Array.isArray(value)) return value.flatMap(options)
  if (typeof value === 'string') {
    const prefix = value.startsWith('#') ? '#' : ''
    const id = value.slice(prefix.length)
    return /^[a-z0-9_./-]+(:[a-z0-9_./-]+)?$/.test(id)
      ? [`${prefix}${id.includes(':') ? id : `minecraft:${id}`}`] : []
  }
  const data = object(value)
  if (typeof data.tag === 'string') return options(`#${data.tag}`)
  const item = data.item ?? data.id
  return typeof item === 'string' ? options(item) : []
}

function slot(value: unknown): Slot {
  const ids = [...new Set(options(value))]
  const count = object(value).count
  return ids.length ? { options: ids, count: typeof count === 'number' && count > 1 ? count : undefined } : null
}

function slotsFor(recipe: Recipe) {
  let raw: Record<string, unknown> = {}
  if (recipe.rawJson) {
    try {
      raw = object(JSON.parse(recipe.rawJson))
    } catch { /* Use the registry ingredients when recipe JSON is incomplete. */ }
  }

  const type = typeof raw.type === 'string' ? raw.type : recipe.type
  const furnace = /(?:^|:)(smelting|blasting|smoking|campfire_cooking)$/.test(type)
  const cooking = !furnace && /cooking|cooking_pot/.test(type)
  const pattern = raw.pattern
  const key = object(raw.key)
  let inputs: Slot[] = []
  if (Array.isArray(pattern) && pattern.every(row => typeof row === 'string')) {
    inputs = Array.from({ length: 9 }, (_, index) => {
      const symbol = pattern[Math.floor(index / 3)]?.[index % 3]
      return symbol && symbol !== ' ' ? slot(key[symbol]) : null
    })
  } else if (Array.isArray(raw.ingredients)) {
    inputs = raw.ingredients.map(slot)
  } else if (raw.ingredient !== undefined || raw.input !== undefined) {
    inputs = [slot(raw.ingredient ?? raw.input)]
  }
  if (!inputs.some(Boolean)) {
    inputs = recipe.ingredients.map(({ kind, value, count }) =>
      slot({ [kind === 'tag' ? 'tag' : 'item']: value, count }))
  }
  if (cooking && raw.container) inputs.push(slot(raw.container))

  const result = slot(raw.result)
  const rawCount = object(raw.result).count ?? raw.count
  const resultCount = typeof rawCount === 'number' && rawCount > 0 ? rawCount : recipe.resultCount
  return {
    furnace, cooking, inputs,
    output: { options: result?.options ?? [recipe.resultItem], count: resultCount },
  }
}

function ingredientIcon(id: string, tags: RegistrySnapshot['tags']) {
  return id.startsWith('#') ? tags[id.slice(1)]?.[0] ?? id : id
}

function Ingredient({ value, size = 'grid', countPrefix }: {
  value: Slot; size?: 'strip' | 'grid'; countPrefix?: string
}) {
  const { tags } = useContext(RecipeAssets)
  if (!value) return <ItemIcon size={size} />
  const id = value.options[0]
  const label = value.options.map(option => option.startsWith('#')
    ? `${displayName(option)} (#${option.slice(1)})` : displayName(option)).join(' / ')
  const item = ingredientIcon(id, tags)
  return <ItemIcon id={item} label={label} count={value.count} size={size} countPrefix={countPrefix} />
}

function Arrow() {
  return <svg className="recipe-arrow" viewBox="0 0 16 16" shapeRendering="crispEdges" aria-hidden="true">
    <path fill="currentColor" d="M1 7h10V5H9V3h2v2h2v2h2v2h-2v2h-2v2H9v-2h2V9H1z" />
  </svg>
}

type RecipeSlots = ReturnType<typeof slotsFor>

export function RecipeGrid({ recipe }: { recipe: Recipe }) {
  return <Grid data={slotsFor(recipe)} />
}

function Grid({ data }: { data: RecipeSlots }) {
  const { furnace, cooking, inputs, output } = data
  const slots = furnace ? [inputs[0] ?? null] : cooking ? inputs
    : Array.from({ length: 9 }, (_, index) => inputs[index] ?? null)
  return <>
    <span className="recipe-grid-label">{furnace ? 'Furnace' : cooking ? 'Cooking pot' : 'Crafting grid'}</span>
    <span className="recipe-grid">
      <span className={furnace || cooking ? 'recipe-input-strip' : 'recipe-matrix'}>
        {slots.map((value, index) => <Ingredient key={index} value={value} />)}
      </span>
      <Arrow />
      <Ingredient value={output} />
    </span>
  </>
}

export function RecipePreview({ recipe, children, hoverWithin }: {
  recipe: Recipe; children?: ReactNode; hoverWithin?: 'tr' | 'td'
}) {
  const trigger = useRef<HTMLSpanElement>(null)
  const { tags } = useContext(RecipeAssets)
  const [position, setPosition] = useState<{ left: number; top: number; above: boolean } | null>(null)
  const data = useMemo(() => slotsFor(recipe), [recipe])
  const stacked = new Map<string, { options: string[]; count: number }>()
  const optionGroups = new Map<string, string>()
  for (const value of data.inputs) {
    if (!value) continue
    const optionKey = [...value.options].sort().join(' ')
    const icon = ingredientIcon(value.options[0], tags)
    const key = optionGroups.get(optionKey) ?? (icon.startsWith('#') ? icon : displayName(icon).toLowerCase())
    optionGroups.set(optionKey, key)
    const previous = stacked.get(key)
    const count = (previous?.count ?? 0) + (value.count ?? 1)
    const options = previous ? [...new Set([...previous.options, ...value.options])] : value.options
    stacked.set(key, { options, count })
  }
  const ingredients = [...stacked]
  const limit = 5

  function open() {
    const rect = trigger.current?.getBoundingClientRect()
    if (!rect) return
    const width = Math.min(256, window.innerWidth - 16)
    const height = 184
    const above = window.innerHeight - rect.bottom < height && rect.top > window.innerHeight - rect.bottom
    setPosition({ left: Math.max(8, Math.min(rect.left, window.innerWidth - width - 8)),
      top: above ? rect.top : rect.bottom, above })
  }

  useEffect(() => {
    if (!hoverWithin) return
    const area = trigger.current?.closest(hoverWithin)
    if (!area) return
    function close() {
      if (!trigger.current?.matches(':focus-within')) setPosition(null)
    }
    area.addEventListener('mouseenter', open)
    area.addEventListener('mouseleave', close)
    return () => {
      area.removeEventListener('mouseenter', open)
      area.removeEventListener('mouseleave', close)
    }
  }, [hoverWithin])

  useEffect(() => {
    if (!position) return
    const reposition = () => {
      if (trigger.current?.matches(':focus-within')) open()
      else setPosition(null)
    }
    window.addEventListener('scroll', reposition, true)
    window.addEventListener('resize', reposition)
    return () => {
      window.removeEventListener('scroll', reposition, true)
      window.removeEventListener('resize', reposition)
    }
  }, [position])

  return <span className="recipe-preview" ref={trigger} tabIndex={0}
    aria-label={`Recipe for ${displayName(recipe.resultItem)}`}
    onMouseEnter={open} onMouseLeave={() => {
      if (!hoverWithin && !trigger.current?.matches(':focus-within')) setPosition(null)
    }}
    onFocus={open} onBlur={() => { if (!trigger.current?.matches(':hover')) setPosition(null) }}
    onKeyDown={event => {
      if (event.key === 'Escape') setPosition(null)
      if (event.key === 'Enter' || event.key === ' ') {
        event.preventDefault()
        if (position) setPosition(null)
        else open()
      }
    }}>
    {children}
    <span className="recipe-strip">
      {ingredients.slice(0, limit).map(([key, value], index) => <Fragment key={key}>
        {index > 0 && <span aria-hidden="true">+</span>}
        <Ingredient value={value.count === 1 ? { options: value.options } : value} size="strip" countPrefix="×" />
      </Fragment>)}
      {ingredients.length > limit && <span className="recipe-more">+{ingredients.length - limit}</span>}
      <Arrow />
      <Ingredient value={data.output} size="strip" />
    </span>
    {position && <span className="recipe-popover" data-above={position.above}
      style={{ left: position.left, top: position.top }}>
      <Grid data={data} />
    </span>}
  </span>
}
