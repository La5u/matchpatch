import { useId, useMemo, useState } from 'react'
import ItemIcon from './ItemIcon'
import { RecipeGrid, RecipePreview } from './RecipeGrid'
import type { Dispatch, SetStateAction } from 'react'
import { displayName, groupName, isPositiveInteger, isResourceId, NO_RECIPE_SOURCE } from './Triage'
import type { ManualPatch, RegistrySnapshot, SnapshotRecipe } from './types'

const SEARCH_LIMIT = 30

function findMatches<T>(entries: { value: T; search: string }[], query: string) {
  const terms = query.trim().toLowerCase().split(/\s+/)
  const matches: T[] = []
  for (const { value, search } of entries) {
    if (!terms.every(term => search.includes(term))) continue
    matches.push(value)
    if (matches.length === SEARCH_LIMIT) break
  }
  return matches
}

function TagInput({ tags, value, onChange }: {
  tags: { value: string; search: string }[]
  value: string
  onChange: (value: string) => void
}) {
  const id = useId()
  return <label>Target tag
    <input type="text" list={id} value={value} required spellCheck={false} autoComplete="off"
      placeholder="forge:tools/knives" onChange={event => onChange(event.target.value)} />
    <datalist id={id}>{findMatches(tags, value.replace(/^#/, '')).map(tag =>
      <option key={tag} value={value.startsWith('#') ? `#${tag}` : tag} />,
    )}</datalist>
  </label>
}

export default function ManualFix({ snapshot, patch, setPatch, removedRecipes, showTechnical }: {
  snapshot: RegistrySnapshot
  patch: ManualPatch
  setPatch: Dispatch<SetStateAction<ManualPatch>>
  removedRecipes: ReadonlySet<string>
  showTechnical: boolean
}) {
  const [itemQuery, setItemQuery] = useState('')
  const [pickedItem, setPickedItem] = useState('')
  const [tagInput, setTagInput] = useState('')
  const [tagError, setTagError] = useState('')
  const [recipeQuery, setRecipeQuery] = useState('')
  const [recipe, setRecipe] = useState<SnapshotRecipe | null>(null)
  const [fromItem, setFromItem] = useState('')
  const [rewriteTag, setRewriteTag] = useState('')
  const [count, setCount] = useState('')
  const [recipeError, setRecipeError] = useState('')
  const items = useMemo(() => snapshot.items.map(value => ({
    value, search: `${value.id} ${value.displayName} ${value.modId}`.toLowerCase(),
  })), [snapshot])
  const recipes = useMemo(() => snapshot.recipes.map(value => ({
    value, search: `${value.id} ${value.resultItem} ${value.modId} ${value.type} ${displayName(value.resultItem)}`.toLowerCase(),
  })), [snapshot])
  const tags = useMemo(() => Object.keys(snapshot.tags).sort().map(value => ({ value, search: value })), [snapshot])
  const itemMatches = pickedItem ? [] : findMatches(items, itemQuery)
  const recipeMatches = recipe ? [] : findMatches(recipes, recipeQuery)
  const itemId = itemQuery.trim()
  const tagId = tagInput.trim().replace(/^#/, '')
  const rewriteTagId = rewriteTag.trim().replace(/^#/, '')
  const missingSource = isResourceId(itemId.replace(/^#/, '')) && (itemId.startsWith('#')
    ? !Object.hasOwn(snapshot.tags, itemId.slice(1)) : !items.some(({ value }) => value.id === itemId))
  const rewritable = recipe?.rewritable ?? Boolean(recipe?.rawJson)

  return <div className="manual-grid">
    <section className="table-card manual-card" aria-labelledby="manual-tag-heading">
      <h3 id="manual-tag-heading">Add items to a group</h3>
      {!showTechnical && <p className="manual-muted">Turn on Show technical details to edit ingredient groups.</p>}
      {showTechnical && <form className="manual-form" onSubmit={event => {
        event.preventDefault()
        const item = itemQuery.trim()
        const tag = tagInput.trim().replace(/^#/, '')
        if (!isResourceId(item.replace(/^#/, '')) || !isResourceId(tag)) {
          setTagError('Use namespaced IDs for the item or tag reference and the target tag.')
          return
        }
        if (item === `#${tag}`) {
          setTagError('Choose a different source tag.')
          return
        }
        if (patch.tagAdditions.some(entry => entry.item === item && entry.tag === tag)) {
          setTagError('This tag addition is already queued.')
          return
        }
        setPatch(previous => ({ ...previous, tagAdditions: [...previous.tagAdditions, { item, tag }] }))
        setTagError('')
      }}>
        <label>Item or tag reference
          <input type="text" value={itemQuery} required spellCheck={false} autoComplete="off"
            placeholder="Search items or enter an ID or #other:tag" onChange={event => {
              setItemQuery(event.target.value)
              setPickedItem('')
              setTagError('')
            }} />
        </label>
        {pickedItem && <div className="item-name"><ItemIcon decorative id={pickedItem} />{displayName(pickedItem)}</div>}
        {itemMatches.length > 0 && <ul className="manual-matches" aria-label="Matching items">
          {itemMatches.map(item => <li key={item.id}>
            <button type="button" onClick={() => {
              setItemQuery(item.id)
              setPickedItem(item.id)
              setTagError('')
            }}><span className="item-name"><ItemIcon decorative id={item.id} /><span><strong>{item.displayName}</strong>
              <code className="block">{item.id}</code></span></span></button>
          </li>)}
        </ul>}
        <TagInput tags={tags} value={tagInput} onChange={value => {
          setTagInput(value)
          setTagError('')
        }} />
        {missingSource && <p className="export-warning" role="status">
          <code>{itemId}</code> is missing from this snapshot. You can still add it as an optional tag entry.
        </p>}
        {isResourceId(tagId) && !Object.hasOwn(snapshot.tags, tagId) && <p className="manual-muted">This creates a new tag.</p>}
        {tagError && <p className="error-text" role="alert">{tagError}</p>}
        <button className="button primary" type="submit">Add to Patch</button>
      </form>}
      {patch.tagAdditions.length > 0 && <ul className="manual-queue" aria-label="Queued manual tag additions">
        {patch.tagAdditions.map(entry => <li key={`${entry.tag} ${entry.item}`}>
          <span className="item-name"><ItemIcon decorative id={entry.item} />{showTechnical ? <><code>{entry.item}</code> → <code>#{entry.tag}</code></>
            : `${entry.item.startsWith('#') ? groupName(entry.item) : displayName(entry.item)} → ${groupName(entry.tag)}`}</span>
          <button className="text-button remove" type="button" aria-label={`Remove ${entry.item} from #${entry.tag}`}
            onClick={() => {
              setPatch(previous => ({ ...previous, tagAdditions: previous.tagAdditions.filter(value => value !== entry) }))
              setTagError('')
            }}>Remove</button>
        </li>)}
      </ul>}
    </section>
    <section className="table-card manual-card" aria-labelledby="manual-recipe-heading">
      <h3 id="manual-recipe-heading">Change or disable a recipe</h3>
      <label>Recipe
        <input type="text" value={recipe ? (showTechnical ? recipe.id : displayName(recipe.resultItem)) : recipeQuery} spellCheck={false} autoComplete="off"
          placeholder="Search by recipe, result, mod, or type" onChange={event => {
            setRecipeQuery(event.target.value)
            setRecipe(null)
          }} />
      </label>
      {!recipe && (recipeMatches.length
        ? <ul className="manual-matches" aria-label="Matching recipes">
          {recipeMatches.map(match => <li key={match.id}>
            <button type="button" onClick={() => {
              setRecipe(match)
              setRecipeQuery(showTechnical ? match.id : displayName(match.resultItem))
              setFromItem('')
              setRewriteTag('')
              setCount('')
              setRecipeError('')
            }}><span className="item-name"><ItemIcon decorative id={match.resultItem} /><span><strong>{displayName(match.resultItem)}</strong>
              {showTechnical && <code className="block">{match.id} · {match.type}</code>}</span></span></button>
            <RecipePreview recipe={match} />
          </li>)}
        </ul>
        : <p className="manual-muted">No recipes match your search.</p>)}
      {recipe && <div className="manual-form">
        <p className="item-name"><ItemIcon decorative id={recipe.resultItem} />Makes {recipe.resultCount}× {displayName(recipe.resultItem)}
          {showTechnical && <code>{recipe.resultItem}</code>}</p>
        <div className="manual-recipe-grid"><RecipeGrid recipe={recipe} /></div>
        {!rewritable && <p className="manual-muted">{NO_RECIPE_SOURCE}</p>}
        {rewritable && recipe.ingredients.some(ingredient => ingredient.kind === 'item') &&
          <p className="manual-muted">{showTechnical ? 'Select an item ingredient to replace it with a group.'
            : 'Turn on Show technical details to replace ingredients.'}</p>}
        <div className="manual-ingredients" role="group" aria-label="Recipe ingredients">
          {recipe.ingredients.map(({ kind, value, count }, index) => {
            const name = showTechnical ? `${kind === 'tag' ? '#' : ''}${value}`
              : kind === 'tag' ? groupName(value) : displayName(value)
            const label = `${count > 1 ? `${count}× ` : ''}${name}`
            return kind === 'item' && showTechnical
            ? <button className="button" type="button" key={index} aria-pressed={fromItem === value}
              disabled={!rewritable} title={!rewritable ? NO_RECIPE_SOURCE : undefined}
              onClick={() => {
                const queued = patch.recipeRewrites.find(rewrite => rewrite.recipeId === recipe.id && rewrite.fromItem === value)
                setFromItem(value)
                setRewriteTag(queued?.toTag ?? '')
                setCount(String(queued?.outputCountOverride ?? ''))
                setRecipeError('')
              }}><ItemIcon decorative id={value} /><code>{label}</code></button>
            : <span className="manual-muted item-name" key={index}><ItemIcon decorative id={kind === 'tag' ? `#${value}` : value} />{label}</span>
          })}
          {!recipe.ingredients.length && <span className="manual-muted">No ingredients listed in the snapshot.</span>}
        </div>
        {showTechnical && rewritable && fromItem && <form className="manual-form" aria-label={`Rewrite ${fromItem}`} onSubmit={event => {
          event.preventDefault()
          const toTag = rewriteTag.trim().replace(/^#/, '')
          if (!isResourceId(toTag) || (count && !isPositiveInteger(count))) {
            setRecipeError('Use a namespaced tag and a positive whole number if overriding the output count.')
            return
          }
          const outputCountOverride = count ? Number(count) : null
          const rewrite = { recipeId: recipe.id, fromItem, toTag, outputCountOverride }
          setPatch(previous => ({
            ...previous,
            recipeRewrites: previous.recipeRewrites
              .filter(entry => entry.recipeId !== recipe.id || entry.fromItem !== fromItem)
              .map(entry => entry.recipeId === recipe.id && outputCountOverride !== null
                ? { ...entry, outputCountOverride: null } : entry)
              .concat(rewrite),
          }))
          setRecipeError('')
          setFromItem('')
        }}>
          <TagInput tags={tags} value={rewriteTag} onChange={setRewriteTag} />
          {isResourceId(rewriteTagId) && !Object.hasOwn(snapshot.tags, rewriteTagId) &&
            !patch.tagAdditions.some(entry => entry.tag === rewriteTagId) &&
            <p className="export-warning" role="status">This tag is missing from the snapshot. Include tag additions before applying.</p>}
          <label>Output count (optional)
            <input className="count-input" type="number" min="1" max="2147483647" step="1" value={count}
              placeholder={String(recipe.resultCount)} onChange={event => setCount(event.target.value)} />
          </label>
          {recipeError && <p className="error-text" role="alert">{recipeError}</p>}
          <button className="button primary" type="submit">Add Recipe Rewrite</button>
        </form>}
        {removedRecipes.has(recipe.id)
          ? <p className="manual-muted">This recipe is queued for removal.</p>
          : <button className="button remove" type="button" onClick={() => {
            setPatch(previous => ({ ...previous, recipeRemovals: [...previous.recipeRemovals, recipe.id] }))
          }}>Disable This Recipe</button>}
      </div>}
      {(patch.recipeRewrites.length > 0 || patch.recipeRemovals.length > 0) &&
        <ul className="manual-queue" aria-label="Queued manual recipe changes">
          {patch.recipeRewrites.map(entry => <li key={`${entry.recipeId} ${entry.fromItem}`}>
            <div>
              <strong className="item-name"><ItemIcon decorative id={snapshot.recipes.find(recipe => recipe.id === entry.recipeId)?.resultItem ?? entry.recipeId} />Update {showTechnical ? <code>{entry.recipeId}</code> : displayName(entry.recipeId)}</strong>
              <span className="item-name"><ItemIcon decorative id={entry.fromItem} />{showTechnical ? <><code>{entry.fromItem}</code> → <code>#{entry.toTag}</code></>
                : `${displayName(entry.fromItem)} → ${groupName(entry.toTag)}`}</span>
              {entry.outputCountOverride !== null && <span>Makes {entry.outputCountOverride}</span>}
              {removedRecipes.has(entry.recipeId) && <span className="manual-muted">Paused while recipe is disabled</span>}
            </div>
            <button className="text-button remove" type="button" aria-label={`Remove rewrite of ${entry.fromItem} in ${entry.recipeId}`}
              onClick={() => setPatch(previous => ({
                ...previous, recipeRewrites: previous.recipeRewrites.filter(rewrite => rewrite !== entry),
              }))}>Remove</button>
          </li>)}
          {patch.recipeRemovals.map(id => <li key={id}>
            <span className="item-name"><ItemIcon decorative id={snapshot.recipes.find(recipe => recipe.id === id)?.resultItem ?? id} />Disable {showTechnical ? <code>{id}</code> : displayName(id)}</span>
            <button className="text-button remove" type="button" aria-label={`Undo removal of ${id}`}
              onClick={() => setPatch(previous => ({
                ...previous, recipeRemovals: previous.recipeRemovals.filter(recipeId => recipeId !== id),
              }))}>Remove</button>
          </li>)}
        </ul>}
    </section>
  </div>
}
