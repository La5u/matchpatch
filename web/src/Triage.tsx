import ItemIcon from './ItemIcon'
import { displayName, humanize } from './names'
export { displayName } from './names'
import { useContext, useState } from 'react'
import { RecipeAssets, RecipePreview } from './RecipeGrid'
import type { ReactNode } from 'react'
import type { BrokenTagFinding, DuplicateGroup, HardcodedRecipeFinding, RecipeCollisionFinding, SnapshotRecipe, UntaggedFinding, WoodMatrix } from './types'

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
  return modNames[id] ?? displayName(id)
}

export function groupName(tag: string) {
  const name = displayName(tag).toLowerCase()
  if (name === 'raw fishes') return 'raw fish'
  if (name === 'cooked fishes') return 'cooked fish'
  if (name === 'wooden' && tag.includes('/')) return `wooden ${tag.split(':').at(-1)!.split('/')[0]}`
  if (name === 'cobbled' || name === 'smooth' || name === 'stripped') {
    const parent = tag.split(':').at(-1)!.split('/').at(-2) ?? ''
    return `${name} ${humanize(parent).toLowerCase()}`.trim()
  }
  return name
}

function fallbackIngredients(ids: string[]): SnapshotRecipe['ingredients'] {
  return ids.map(id => ({
    kind: id.startsWith('#') ? 'tag' : 'item', value: id.replace(/^#/, ''), count: 1,
  }))
}

function sharedInput(input: string) {
  return input.replace(/#?[a-z0-9_.-]+:[a-z0-9_./-]+/g, id => id.startsWith('#') ? groupName(id) : displayName(id))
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

function SelectableRow({ id, label, selected, setSelected, disabled, children }: SelectionProps & {
  id: string
  label: string
  disabled?: boolean
  children: ReactNode
}) {
  const checked = selected.has(id)
  return <tr className={checked ? 'selected-row' : undefined} data-selectable={!disabled || undefined}
    onClick={disabled ? undefined : event => {
      if (!(event.target as Element).closest('input, button, label, a, select') && !window.getSelection()?.toString()) {
        setSelected([id], !checked)
      }
    }}>
    <td><input type="checkbox" aria-label={label} disabled={disabled} checked={checked}
      onChange={event => setSelected([id], event.target.checked)} /></td>
    {children}
  </tr>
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

export function UntaggedTable({ findings, showTechnical, ...selection }: SelectionProps & {
  findings: UntaggedFinding[]
  showTechnical: boolean
}) {
  const { selected, setSelected } = selection
  const filters = useSearch(findings, finding => [
    finding.displayName, finding.itemId, finding.suggestedTag, groupName(finding.suggestedTag),
    finding.reason, ...finding.existingTags,
  ])
  const high = filters.visible.filter(finding => finding.confidence >= 0.85)
  return <div className="table-card">
    <FilterBar filters={filters} placeholder={showTechnical ? 'Search items or tags…' : 'Search items or groups…'} action={
      <button className="button bulk" type="button" title="Select matching items with at least 85% confidence"
        disabled={!high.some(finding => !selected.has(finding.id))}
        onClick={() => setSelected(high.map(finding => finding.id), true)}>
        Select recommended (85%+)
      </button>
    } />
    <div className="table-scroll">
      <table className="untagged-table">
        <thead><tr>
          <th scope="col" className="check-col"><span className="sr-only">Select fix</span></th>
          <th scope="col">Item</th><th scope="col">Mod</th><th scope="col">Add to shared group</th>
          <th scope="col">Confidence</th>{showTechnical && <th scope="col">Reason</th>}
        </tr></thead>
        <tbody>
          {filters.visible.map(finding => <SelectableRow key={finding.id} id={finding.id}
            label={`Select fix for ${finding.displayName}`} {...selection}>
            <td><div className="item-name"><ItemIcon decorative id={finding.itemId} label={finding.displayName} />{finding.displayName}
              {showTechnical && finding.isFood && <span className="chip nutrition">+{finding.nutrition} food</span>}
            </div>
              {showTechnical && <code className="subtle">{finding.itemId}</code>}
            </td>
            <td><Mod id={finding.modId} /></td>
            <td><span className="group-name">{groupName(finding.suggestedTag)}</span>
              {showTechnical && <code className="subtle block">#{finding.suggestedTag}</code>}
            </td>
            <td><Confidence value={finding.confidence} /></td>
            {showTechnical && <td className="reason">{finding.reason}</td>}
          </SelectableRow>)}
          {!filters.visible.length && <tr><td className="empty" colSpan={showTechnical ? 6 : 5}>No items match your filters.</td></tr>}
        </tbody>
      </table>
    </div>
    <TableCounts shown={filters.visible.length} total={findings.length} selected={selected.size} noun="items"
      clear={() => setSelected([...selected], false)} />
  </div>
}

export const NO_RECIPE_SOURCE = 'This recipe is generated by a mod. You can disable it in Manual Fix.'

export function RecipeTable({ findings, groups, showTechnical, overrides, setOverride, ...selection }: SelectionProps & {
  findings: HardcodedRecipeFinding[]
  groups: DuplicateGroup[]
  showTechnical: boolean
  overrides: Record<string, string>
  setOverride: (recipeId: string, value: string) => void
}) {
  const { selected, setSelected } = selection
  const { recipes } = useContext(RecipeAssets)
  const groupItems = new Map(groups.map(group => [group.id, group.items]))
  const filters = useSearch(findings, finding => [
    finding.recipeId, finding.recipeType, finding.resultItem, finding.hardcodedItem, finding.suggestedTag, finding.reason,
    displayName(finding.resultItem), displayName(finding.hardcodedItem), groupName(finding.suggestedTag),
  ])
  return <div className="table-card">
    <FilterBar filters={filters} placeholder="Search recipes or ingredients…" />
    <div className="table-scroll">
      <table className="recipe-table">
        <thead><tr>
          <th scope="col" className="check-col"><span className="sr-only">Select fix</span></th>
          <th scope="col">Ingredient change</th><th scope="col">Mod</th><th scope="col">Makes</th>
        </tr></thead>
        <tbody>
          {filters.visible.map(finding => {
            const value = overrides[finding.recipeId] ?? ''
            const recipe = displayName(finding.resultItem)
            const ingredient = displayName(finding.hardcodedItem)
            const disabled = finding.rewritable === false
            const equivalents = groupItems.get(finding.duplicateGroupId ?? '')
            return <SelectableRow key={finding.id} id={finding.id} disabled={disabled}
              label={`Let ${recipe} use alternatives to ${ingredient}`} {...selection}>
              <td><RecipePreview hoverWithin="tr" recipe={recipes.get(finding.recipeId) ?? {
                type: finding.recipeType, resultItem: finding.resultItem, resultCount: finding.resultCount,
                ingredients: fallbackIngredients([finding.hardcodedItem]),
              }}>
                <span className="item-name"><ItemIcon decorative id={finding.resultItem} /><strong>{recipe}</strong></span>
              </RecipePreview>
                <div className="reason">Requires {ingredient}</div>
                {!disabled && <div className="reason"><span aria-hidden="true">→ </span>Let it accept {equivalents
                  ? `equivalent items from ${[...new Set(equivalents.map(item => modName(item.modId)))].join(' and ')}`
                  : `any ${groupName(finding.suggestedTag)}`}</div>}
                {disabled && <div className="reason">{NO_RECIPE_SOURCE}</div>}
                {showTechnical && <div className="subtle block"><code>{finding.recipeId} · {finding.recipeType}</code><br />
                  <code>{finding.hardcodedItem} → #{finding.suggestedTag}</code>
                </div>}
              </td>
              <td><Mod id={finding.modId} /></td>
              <td><input type="number" disabled={disabled} className="count-input" min="1" max="2147483647" step="1"
                aria-label={`Makes for ${recipe} (${ingredient})`}
                aria-invalid={value !== '' && !isPositiveInteger(value)}
                value={value} placeholder={String(finding.resultCount)}
                onChange={event => setOverride(finding.recipeId, event.target.value)} /></td>
            </SelectableRow>
          })}
          {!filters.visible.length && <tr><td className="empty" colSpan={4}>No recipes match your filters.</td></tr>}
        </tbody>
      </table>
    </div>
    <TableCounts shown={filters.visible.length} total={findings.length} selected={selected.size} noun="ingredient fixes"
      clear={() => setSelected([...selected], false)} />
  </div>
}

export function DuplicateTable({ groups, showTechnical, editedTags, setTag, ...selection }: SelectionProps & {
  groups: DuplicateGroup[]
  showTechnical: boolean
  editedTags: Record<string, string>
  setTag: (id: string, tag: string) => void
}) {
  return <div className="table-card">
    <div className="table-scroll">
      <table className="duplicates-table">
        <thead><tr>
          <th scope="col" className="check-col"><span className="sr-only">Select fix</span></th>
          <th scope="col">Item group</th><th scope="col">Equivalent items</th><th scope="col">Share in recipes as</th>
        </tr></thead>
        <tbody>
          {groups.map(group => {
            const value = editedTags[group.id] ?? group.suggestedTag
            return <SelectableRow key={group.id} id={group.id} label={`Group ${group.normalizedName}`} {...selection}>
              <td><strong>{humanize(group.normalizedName)}</strong>
                <div className="subtle block">{group.items.length} items</div>
                {showTechnical && group.sharedTags.length > 0 && <div className="subtle block">Shared: {group.sharedTags.join(', ')}</div>}
              </td>
              <td><ul className="item-list">{group.items.map(item => <li key={item.id}>
                <ItemIcon decorative id={item.id} label={item.displayName} />
                <span><strong>{item.displayName}</strong>{showTechnical && <code className="subtle block">{item.id}</code>}</span>
                <Mod id={item.modId} />
              </li>)}</ul></td>
              <td>{showTechnical ? <label className="tag-field">
                <span aria-hidden="true">#</span>
                <input type="text" spellCheck={false} aria-label={`Tag for ${group.normalizedName}`}
                  aria-invalid={!isResourceId(value.trim())} value={value}
                  onChange={event => setTag(group.id, event.target.value)}
                  onBlur={() => setTag(group.id, value.trim().replace(/^#/, ''))} />
              </label> : <span className="group-name">{groupName(value)}</span>}</td>
            </SelectableRow>
          })}
          {!groups.length && <tr><td className="empty" colSpan={4}>No duplicate items found.</td></tr>}
        </tbody>
      </table>
    </div>
    <TableCounts shown={groups.length} total={groups.length} selected={selection.selected.size} noun="groups"
      clear={() => selection.setSelected([...selection.selected], false)} />
  </div>
}

export function CoverageTable({ matrix, showTechnical }: { matrix: WoodMatrix; showTechnical: boolean }) {
  return <>
    <div className="table-card">
      <div className="table-scroll">
        <table className="matrix-table">
          <thead><tr><th scope="col">Wood set</th>{matrix.decorMods.map(mod => <th scope="col" key={mod.modId}>{mod.name}</th>)}</tr></thead>
          <tbody>
            {matrix.decorMods.length > 0 && matrix.woodSets.map(wood => <tr key={wood.woodId}>
              <th scope="row"><span className="item-name"><ItemIcon decorative id={wood.plankId} /><strong>{wood.name}</strong></span>{showTechnical && <code className="subtle block">{wood.plankId}</code>}</th>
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

export function CollisionTable({ findings, selected, clearRemovals, chooseRecipe, showTechnical }: {
  findings: RecipeCollisionFinding[]
  selected: ReadonlySet<string>
  clearRemovals: (ids: string[]) => void
  chooseRecipe: (keep: string, disable: string) => void
  showTechnical: boolean
}) {
  const { recipes } = useContext(RecipeAssets)
  const [query, setQuery] = useState('')
  const needle = query.trim().toLowerCase()
  const visible = findings.filter(finding => [finding.recipeA, finding.recipeB, finding.resultA,
    finding.resultB, finding.recipeType, sharedInput(finding.conflictingInput), finding.conflictingInput,
    displayName(finding.resultA), displayName(finding.resultB)].some(value => value.toLowerCase().includes(needle)))
  const disabled = new Set(findings.flatMap(({ recipeA, recipeB }) => [recipeA, recipeB]).filter(id => selected.has(id)))
  return <div className="table-card">
    <div className="filter-bar">
      <label className="search-box">
        <span className="search-icon" aria-hidden="true" />
        <input type="search" aria-label="Search conflicts" placeholder="Search conflicts…" value={query}
          onChange={event => setQuery(event.target.value)} />
      </label>
    </div>
    <div className="table-scroll">
      <table className="collision-table">
        <thead><tr><th scope="col">Recipe A</th><th scope="col">Recipe B</th><th scope="col">Shared input</th></tr></thead>
        <tbody>
          {visible.map(finding => {
            const a = displayName(finding.resultA)
            const b = displayName(finding.resultB)
            const sharedIds = finding.conflictingInput.match(/#?[a-z0-9_.-]+:[a-z0-9_./-]+/g) ?? []
            const ingredients = fallbackIngredients(sharedIds)
            return <tr key={finding.id}>
              {([
                ['A', finding.recipeA, a, finding.modA, 'B', finding.recipeB, b, finding.resultA],
                ['B', finding.recipeB, b, finding.modB, 'A', finding.recipeA, a, finding.resultB],
              ] as const).map(([side, keep, name, mod, otherSide, disable, otherName, resultItem]) => <td key={side}>
                <RecipePreview hoverWithin="td" recipe={recipes.get(keep) ?? {
                  type: finding.recipeType, resultItem, resultCount: 1, ingredients,
                }}>
                  <span className="item-name"><ItemIcon decorative id={resultItem} />{name} <Mod id={mod} /></span>
                </RecipePreview>
                {showTechnical && <code className="subtle block">{keep}</code>}
                {selected.has(keep) && <div className="subtle block">Queued to disable</div>}
                <button className="button conflict-choice" type="button"
                  aria-label={`Keep ${side} / Disable ${otherSide} (${name} / ${otherName})`}
                  aria-pressed={!selected.has(keep) && selected.has(disable)}
                  onClick={() => chooseRecipe(keep, disable)}>Keep {side} / Disable {otherSide}</button>
              </td>)}
              <td><div className="item-name">{sharedIds.map((id, index) => <ItemIcon key={index} id={id} />)}</div>
                {sharedInput(finding.conflictingInput)}
                {showTechnical && <div className="reason"><code>{finding.conflictingInput}</code><br />{finding.reason}</div>}
              </td>
            </tr>
          })}
          {!visible.length && <tr><td className="empty" colSpan={3}>No matching conflicts.</td></tr>}
        </tbody>
      </table>
    </div>
    <TableCounts shown={visible.length} total={findings.length} selected={disabled.size}
      noun="conflicts" clear={() => clearRemovals([...disabled])} />
  </div>
}

export function BrokenTagTable({ findings, showTechnical, ...selection }: SelectionProps & {
  findings: BrokenTagFinding[]
  showTechnical: boolean
}) {
  return <div className="table-card">
    <div className="table-scroll">
      <table className="broken-tag-table">
        <thead><tr>
          <th scope="col" className="check-col"><span className="sr-only">Select fix</span></th>
          <th scope="col">Ingredient group</th><th scope="col">Recipes affected</th><th scope="col">Suggested fix</th>
        </tr></thead>
        <tbody>
          {findings.map(finding => <SelectableRow key={finding.id} id={finding.id} {...selection}
            label={`Fix the ${groupName(finding.tag)} group`} disabled={!finding.suggestedBridgeTag}>
            <td><strong className="group-name">{groupName(finding.tag)}</strong>
              <div className="reason">{finding.issueKind === 'split_namespace' ? 'Matching groups are separate' : 'This group has no ingredients'}</div>
              {showTechnical && <><code className="subtle block">#{finding.tag}</code><div className="reason">{finding.reason}</div></>}
            </td>
            <td>{finding.recipeCount} {finding.recipeCount === 1 ? 'recipe' : 'recipes'}
              {showTechnical && finding.sampleRecipes.map(id => <code className="subtle block" key={id}>{id}</code>)}
            </td>
            <td>{finding.suggestedBridgeTag ? <>
              Use {finding.bridgeMemberCount} {finding.bridgeMemberCount === 1 ? 'ingredient' : 'ingredients'} from a matching group
              {showTechnical && <code className="subtle block">{finding.suggestedBridgeTag}</code>}
            </> : 'No matching group found'}</td>
          </SelectableRow>)}
          {!findings.length && <tr><td className="empty" colSpan={4}>No broken groups found.</td></tr>}
        </tbody>
      </table>
    </div>
    <TableCounts shown={findings.length} total={findings.length} selected={selection.selected.size}
      noun="groups" clear={() => selection.setSelected([...selection.selected], false)} />
  </div>
}
