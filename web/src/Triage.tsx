import { useState } from 'react'
import type { BrokenTagFinding, DuplicateGroup, HardcodedRecipeFinding, RecipeCollisionFinding, UntaggedFinding, WoodMatrix } from './types'

const modNames: Record<string, string> = {
  aquaculture: 'Aquaculture 2',
  bakery: 'Let’s Do Bakery',
  biomesoplenty: 'Biomes O’ Plenty',
  farmersdelight: 'Farmer’s Delight',
  mcw_furniture: 'Macaw’s Furniture',
  minecraft: 'Minecraft',
  tide: 'Tide',
}

function modName(id: string) {
  return modNames[id] ?? id
}

export function humanize(value: string) {
  return value.replace(/[_-]/g, ' ').replace(/^./, char => char.toUpperCase())
}

export function isResourceId(value: string) {
  if (!/^[a-z0-9_.-]+:[a-z0-9_./-]+$/.test(value)) return false
  const [namespace, path] = value.split(':')
  return ![namespace, ...path.split('/')].some(part => part === '' || part === '.' || part === '..')
}

export function isPositiveInteger(value: string) {
  return /^\d+$/.test(value) && Number(value) > 0 && Number(value) <= 2147483647
}

function Mod({ id }: { id: string }) {
  return <span className="chip mod-chip" title={id}>{modName(id)}</span>
}

function Confidence({ value }: { value: number }) {
  const percent = Math.round(value * 100)
  return <div className={value >= 0.85 ? 'confidence high' : 'confidence'}
    title={`Confidence ${percent}%`}>
    <span>{percent}%</span><meter aria-label="Confidence" min={0} max={1} value={value} />
  </div>
}

interface SelectionProps {
  selected: ReadonlySet<string>
  setSelected: (ids: string[], checked: boolean) => void
}

interface Filterable {
  modId: string
  category: string
}

function useSearch<T extends Filterable>(findings: T[], searchable: (item: T) => string[]) {
  const [query, setQuery] = useState('')
  const [mod, setMod] = useState('')
  const [category, setCategory] = useState('')
  const mods = [...new Set(findings.map(f => f.modId))].sort((a, b) => modName(a).localeCompare(modName(b)))
  const categories = [...new Set(findings.map(f => f.category))].sort()
  const needle = query.trim().toLowerCase()
  const visible = findings.filter(f =>
    (!mod || f.modId === mod) && (!category || f.category === category) &&
    (!needle || [...searchable(f), modName(f.modId), humanize(f.category)].some(value => value.toLowerCase().includes(needle))),
  )
  return { query, setQuery, mod, setMod, category, setCategory, mods, categories, visible }
}

type Filters = Omit<ReturnType<typeof useSearch>, 'visible'>

function FilterBar({ filters, placeholder, action }: { filters: Filters; placeholder: string; action?: React.ReactNode }) {
  return <div className="filter-bar">
    <label className="search-box">
      <span className="search-icon" aria-hidden="true" />
      <input type="search" aria-label={placeholder} placeholder={placeholder} value={filters.query}
        onChange={event => filters.setQuery(event.target.value)} />
    </label>
    <select aria-label="Filter by category" value={filters.category} onChange={event => filters.setCategory(event.target.value)}>
      <option value="">All categories</option>
      {filters.categories.map(category => <option key={category} value={category}>{humanize(category)}</option>)}
    </select>
    <select aria-label="Filter by mod" value={filters.mod} onChange={event => filters.setMod(event.target.value)}>
      <option value="">All mods</option>
      {filters.mods.map(mod => <option key={mod} value={mod}>{modName(mod)}</option>)}
    </select>
    {action}
  </div>
}

function TableCounts({ shown, total, selected, noun, clear }: {
  shown: number; total: number; selected: number; noun: string; clear: () => void
}) {
  return <div className="table-counts">
    <span>Showing {shown} of {total} {noun}</span>
    {selected > 0 && <button className="text-button" type="button" onClick={clear}>Clear {selected} selected</button>}
  </div>
}

export function UntaggedTable({ findings, selected, setSelected }: SelectionProps & { findings: UntaggedFinding[] }) {
  const filters = useSearch(findings, finding => [
    finding.displayName, finding.itemId, finding.suggestedTag, finding.reason, ...finding.existingTags,
  ])
  const high = filters.visible.filter(finding => finding.confidence >= 0.85)
  return <div className="table-card">
    <FilterBar filters={filters} placeholder="Search items or tags…" action={
      <button className="button bulk" type="button" title="Select matching findings with confidence of at least 0.85"
        disabled={!high.some(finding => !selected.has(finding.id))}
        onClick={() => setSelected(high.map(finding => finding.id), true)}>
        <span aria-hidden="true">✓</span> Select High Confidence (≥0.85)
      </button>
    } />
    <div className="table-scroll">
      <table className="untagged-table">
        <thead><tr>
          <th scope="col" className="check-col"><span className="sr-only">Approve</span></th>
          <th scope="col">Item</th><th scope="col">Mod</th><th scope="col">Suggested tag</th>
          <th scope="col">Confidence</th><th scope="col">Reason</th>
        </tr></thead>
        <tbody>
          {filters.visible.map(finding => <tr key={finding.id} className={selected.has(finding.id) ? 'selected-row' : undefined}>
            <td><input type="checkbox" aria-label={`Approve ${finding.itemId}`} checked={selected.has(finding.id)}
              onChange={event => setSelected([finding.id], event.target.checked)} /></td>
            <td><div className="item-name">{finding.displayName}{finding.isFood &&
              <span className="chip nutrition" title={`Food · ${finding.nutrition} nutrition`}>+{finding.nutrition} food</span>}</div>
              <code className="subtle">{finding.itemId}</code>
            </td>
            <td><Mod id={finding.modId} /></td>
            <td><code className="chip tag">#{finding.suggestedTag}</code></td>
            <td><Confidence value={finding.confidence} /></td>
            <td className="reason">{finding.reason}</td>
          </tr>)}
          {!filters.visible.length && <tr><td className="empty" colSpan={6}>No lookalikes match your filters.</td></tr>}
        </tbody>
      </table>
    </div>
    <TableCounts shown={filters.visible.length} total={findings.length} selected={selected.size} noun="findings"
      clear={() => setSelected([...selected], false)} />
  </div>
}

export const NO_RECIPE_SOURCE = 'Code-generated recipe — no source JSON; use KubeJS or Manual Removal.'

export function RecipeTable({ findings, selected, setSelected, overrides, setOverride }: SelectionProps & {
  findings: HardcodedRecipeFinding[]
  overrides: Record<string, string>
  setOverride: (recipeId: string, value: string) => void
}) {
  const filters = useSearch(findings, finding => [
    finding.recipeId, finding.recipeType, finding.resultItem, finding.hardcodedItem, finding.suggestedTag, finding.reason,
  ])
  return <div className="table-card">
    <FilterBar filters={filters} placeholder="Search recipes or ingredients…" />
    <div className="table-scroll">
      <table className="recipe-table">
        <thead><tr>
          <th scope="col" className="check-col"><span className="sr-only">Convert</span></th>
          <th scope="col">Recipe</th><th scope="col">Result</th><th scope="col">Ingredient change</th>
          <th scope="col">Output count override</th>
        </tr></thead>
        <tbody>
          {filters.visible.map(finding => {
            const value = overrides[finding.recipeId] ?? ''
            return <tr key={finding.id} className={selected.has(finding.id) ? 'selected-row' : undefined}>
              <td title={finding.rewritable === false ? NO_RECIPE_SOURCE : undefined}>
                <input type="checkbox" disabled={finding.rewritable === false}
                aria-label={`Convert ${finding.hardcodedItem} in ${finding.recipeId}`}
                checked={selected.has(finding.id)} onChange={event => setSelected([finding.id], event.target.checked)} /></td>
              <td><code className="strong">{finding.recipeId}</code><code className="subtle block">{finding.recipeType}</code></td>
              <td><span className="result-count">{finding.resultCount}×</span> <code>{finding.resultItem}</code></td>
              <td><code className="block">{finding.hardcodedItem}</code>
                <span className="change-arrow" aria-hidden="true">↳</span> <code className="chip tag">#{finding.suggestedTag}</code>
              </td>
              <td title={finding.rewritable === false ? NO_RECIPE_SOURCE : undefined}>
                <input type="number" disabled={finding.rewritable === false} className="count-input" min="1" max="2147483647" step="1"
                aria-label={`Output count override for ${finding.recipeId} (${finding.hardcodedItem})`}
                aria-invalid={value !== '' && !isPositiveInteger(value)}
                value={value} placeholder={String(finding.resultCount)}
                onChange={event => setOverride(finding.recipeId, event.target.value)} /></td>
            </tr>
          })}
          {!filters.visible.length && <tr><td className="empty" colSpan={5}>No recipes match your filters.</td></tr>}
        </tbody>
      </table>
    </div>
    <TableCounts shown={filters.visible.length} total={findings.length} selected={selected.size} noun="ingredient findings"
      clear={() => setSelected([...selected], false)} />
  </div>
}

export function DuplicateTable({ groups, selected, setSelected, editedTags, setTag }: SelectionProps & {
  groups: DuplicateGroup[]
  editedTags: Record<string, string>
  setTag: (id: string, tag: string) => void
}) {
  return <div className="table-card">
    <div className="table-scroll">
      <table className="duplicates-table">
        <thead><tr>
          <th scope="col" className="check-col"><span className="sr-only">Unify</span></th>
          <th scope="col">Item group</th><th scope="col">Items across mods</th><th scope="col">Unify under tag</th>
        </tr></thead>
        <tbody>
          {groups.map(group => {
            const value = editedTags[group.id] ?? group.suggestedTag
            return <tr key={group.id} className={selected.has(group.id) ? 'selected-row' : undefined}>
              <td><input type="checkbox" aria-label={`Unify ${group.normalizedName}`} checked={selected.has(group.id)}
                onChange={event => setSelected([group.id], event.target.checked)} /></td>
              <td><strong>{humanize(group.normalizedName)}</strong>
                <div className="subtle block">{group.items.length} items</div>
                {group.sharedTags.length > 0 && <div className="shared-tags subtle">Shared: {group.sharedTags.join(', ')}</div>}
              </td>
              <td><ul className="item-list">{group.items.map(item => <li key={item.id}>
                <span><strong>{item.displayName}</strong><code className="subtle block">{item.id}</code></span><Mod id={item.modId} />
              </li>)}</ul></td>
              <td><label className="tag-field">
                <span aria-hidden="true">#</span>
                <input type="text" spellCheck={false} aria-label={`Tag for ${group.normalizedName}`}
                  aria-invalid={!isResourceId(value.trim())} value={value}
                  onChange={event => setTag(group.id, event.target.value)}
                  onBlur={() => setTag(group.id, value.trim().replace(/^#/, ''))} />
              </label></td>
            </tr>
          })}
          {!groups.length && <tr><td className="empty" colSpan={4}>No cross-mod duplicates found.</td></tr>}
        </tbody>
      </table>
    </div>
    <TableCounts shown={groups.length} total={groups.length} selected={selected.size} noun="groups"
      clear={() => setSelected([...selected], false)} />
  </div>
}

export function CoverageTable({ matrix }: { matrix: WoodMatrix }) {
  return <>
    <div className="table-card">
      <div className="table-scroll">
        <table className="matrix-table">
          <thead><tr><th scope="col">Wood set</th>{matrix.decorMods.map(mod => <th scope="col" key={mod.modId}>{mod.name}</th>)}</tr></thead>
          <tbody>
            {matrix.decorMods.length > 0 && matrix.woodSets.map(wood => <tr key={wood.woodId}>
              <th scope="row"><strong>{wood.name}</strong><code className="subtle block">{wood.plankId}</code></th>
              {matrix.decorMods.map(mod => {
                const variants = matrix.coverage[wood.woodId]?.[mod.modId] ?? 0
                return <td key={mod.modId}><span className={variants > 0 ? 'chip covered' : 'chip gap'}>
                  {variants > 0 ? `${variants} ${variants === 1 ? 'variant' : 'variants'}` : '0 · Gap'}
                </span></td>
              })}
            </tr>)}
            {(!matrix.woodSets.length || !matrix.decorMods.length) &&
              <tr><td className="empty" colSpan={matrix.decorMods.length + 1}>No wood sets and decor mods to compare.</td></tr>}
          </tbody>
        </table>
      </div>
    </div>
    <aside className="matrix-note">
      <strong>Filling decor gaps</strong>
      <p>Every Compat adds missing wood variants for supported decor mods. FramedBlocks offers shapes you can cover with the wood you want.
        {' '}<a href="https://www.curseforge.com/minecraft/mc-mods/every-compat" target="_blank" rel="noreferrer">Every Compat</a>
        {' · '}<a href="https://www.curseforge.com/minecraft/mc-mods/framedblocks" target="_blank" rel="noreferrer">FramedBlocks</a>
      </p>
    </aside>
  </>
}

export function CollisionTable({ findings, selected, setSelected }: SelectionProps & { findings: RecipeCollisionFinding[] }) {
  const [query, setQuery] = useState('')
  const needle = query.trim().toLowerCase()
  const visible = findings.filter(finding => [finding.recipeA, finding.recipeB, finding.resultA,
    finding.resultB, finding.recipeType, finding.conflictingInput].some(value => value.toLowerCase().includes(needle)))
  return <div className="table-card">
    <div className="filter-bar">
      <label className="search-box">
        <span className="search-icon" aria-hidden="true" />
        <input type="search" aria-label="Search collisions" placeholder="Search collisions" value={query}
          onChange={event => setQuery(event.target.value)} />
      </label>
    </div>
    <div className="table-scroll">
      <table className="collision-table">
        <thead><tr><th>Recipe A</th><th>Recipe B</th><th>Shared input</th></tr></thead>
        <tbody>
          {visible.map(finding => <tr key={finding.id}>
            {([
              ['A', finding.recipeA, finding.resultA, finding.modA],
              ['B', finding.recipeB, finding.resultB, finding.modB],
            ] as const).map(([side, id, result, mod]) => <td key={side}>
              <Mod id={mod} />
              <div><code>{id}</code></div>
              <div>Produces <code>{result}</code></div>
              <label className="finding-action">
                <input type="checkbox" checked={selected.has(id)} aria-label={`Disable Recipe ${side}: ${id}`}
                  onChange={event => setSelected([id], event.target.checked)} />
                Disable Recipe {side}
              </label>
            </td>)}
            <td><code>{finding.conflictingInput}</code>
              <div className="reason">{humanize(finding.recipeType.replace(/^minecraft:/, ''))} · {finding.reason}</div>
            </td>
          </tr>)}
          {!visible.length && <tr><td colSpan={3}>No matching recipe collisions.</td></tr>}
        </tbody>
      </table>
    </div>
    <TableCounts shown={visible.length} total={findings.length} selected={selected.size}
      noun="collisions" clear={() => setSelected([...selected], false)} />
  </div>
}

export function BrokenTagTable({ findings, selected, setSelected }: SelectionProps & { findings: BrokenTagFinding[] }) {
  return <div className="table-card">
    <div className="table-scroll">
      <table className="broken-tag-table">
        <thead><tr><th>Ingredient tag</th><th>Recipes</th><th>Suggested fix</th></tr></thead>
        <tbody>
          {findings.map(finding => <tr key={finding.id}>
            <td><code>#{finding.tag}</code>
              <div>{finding.issueKind === 'split_namespace' ? 'Split namespace' : 'Empty tag'}</div>
              <div className="reason">{finding.reason}</div>
            </td>
            <td>{finding.recipeCount} {finding.recipeCount === 1 ? 'recipe' : 'recipes'}
              {finding.sampleRecipes.map(id => <div key={id}><code>{id}</code></div>)}
            </td>
            <td>{finding.suggestedBridgeTag ? <>
              <label className="finding-action">
                <input type="checkbox" checked={selected.has(finding.id)}
                  onChange={event => setSelected([finding.id], event.target.checked)} />
                <span>Bridge to <code>{finding.suggestedBridgeTag}</code></span>
              </label>
              <div>{finding.bridgeMemberCount} items in counterpart</div>
            </> : 'No conventional counterpart found'}</td>
          </tr>)}
          {!findings.length && <tr><td colSpan={3}>No broken or split tags found.</td></tr>}
        </tbody>
      </table>
    </div>
    <TableCounts shown={findings.length} total={findings.length} selected={selected.size}
      noun="tags" clear={() => setSelected([...selected], false)} />
  </div>
}
