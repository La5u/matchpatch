import { DEMO_RECIPES } from './demo'
import type { ExportFormat, PatchPlan } from './types'

const json = (value: unknown) => JSON.stringify(value, null, 2)

function dataPath(id: string, directory: string) {
  const match = /^([a-z0-9_.-]+):([a-z0-9_./-]+)$/.exec(id)
  if (!match || match.slice(1).some(part => part.split('/').some(
    segment => segment === '' || segment === '.' || segment === '..',
  ))) {
    throw new Error(`Invalid Minecraft resource ID: ${id}`)
  }
  return `data/${match[1]}/${directory}/${match[2]}.json`
}

function replaceIngredients(value: unknown, replacements: Map<string, string>): unknown {
  if (Array.isArray(value)) {
    return value.map(ingredient => replaceIngredients(ingredient, replacements))
  }
  if (typeof value === 'string' && replacements.has(value)) return { tag: replacements.get(value) }
  if (value === null || typeof value !== 'object') return value

  const { item, ...properties } = value as Record<string, unknown>
  const replacement = typeof item === 'string' ? replacements.get(item) : undefined
  if (replacement !== undefined) return { ...properties, tag: replacement }

  return Object.fromEntries(
    Object.entries(value).map(([key, ingredient]) => [key, replaceIngredients(ingredient, replacements)]),
  )
}

function makeResult(item: string, count: number, modern: boolean) {
  if (!Number.isSafeInteger(count) || count < 1) {
    throw new Error('Recipe output count must be a positive integer.')
  }
  return modern ? { id: item, count } : { item, count }
}

function rewriteRecipes(plan: PatchPlan, modern: boolean, removals: ReadonlySet<string>) {
  const rewritesByRecipe = new Map<string, PatchPlan['recipeRewrites']>()
  for (const rewrite of plan.recipeRewrites) {
    if (removals.has(rewrite.recipeId)) continue
    const rewrites = rewritesByRecipe.get(rewrite.recipeId) ?? []
    rewrites.push(rewrite)
    rewritesByRecipe.set(rewrite.recipeId, rewrites)
  }

  return Array.from(rewritesByRecipe, ([id, rewrites]) => {
    if (!Object.prototype.hasOwnProperty.call(DEMO_RECIPES, id)) {
      throw new Error(`Recipe ${id} is unavailable in the demo.`)
    }

    const base = DEMO_RECIPES[id as keyof typeof DEMO_RECIPES]
    const replacements = new Map(rewrites.map(rewrite => [rewrite.fromItem, rewrite.toTag]))
    const overrides = new Set(rewrites.flatMap(rewrite =>
      rewrite.outputCountOverride == null ? [] : [rewrite.outputCountOverride],
    ))
    if (overrides.size > 1) throw new Error(`Conflicting output counts for recipe ${id}.`)

    const recipe = {
      ...base,
      ...('ingredients' in base ? { ingredients: replaceIngredients(base.ingredients, replacements) } : {}),
      ...('ingredient' in base ? { ingredient: replaceIngredients(base.ingredient, replacements) } : {}),
      ...('key' in base ? { key: replaceIngredients(base.key, replacements) } : {}),
      result: makeResult(base.result.item, overrides.values().next().value ?? base.result.count, modern),
    }
    return { id, recipe, replace: true }
  })
}

export function generateOfflinePreview(format: ExportFormat, plan: PatchPlan): Record<string, string> {
  const modern = plan.mcVersion === '1.21.1'
  const tags = new Map<string, Set<string>>()
  for (const { tag, items } of plan.tagAdditions) {
    const target = tag.replace(/^#/, '')
    const values = tags.get(target) ?? new Set<string>()
    for (const item of items) values.add(item)
    tags.set(target, values)
  }

  const removals = new Set(plan.recipeRemovals)
  for (const { id } of plan.customConversions) {
    if (removals.has(id)) throw new Error(`Multiple patches write recipe ${id}.`)
  }
  const recipes = [
    ...rewriteRecipes(plan, modern, removals),
    ...plan.customConversions.map(({ id, inputItem, outputItem, outputCount }) => ({
      id,
      recipe: {
        type: 'minecraft:crafting_shapeless',
        category: 'misc',
        ingredients: [{ item: inputItem }],
        result: makeResult(outputItem, outputCount, modern),
      },
      replace: false,
    })),
  ]

  if (format === 'kubejs') {
    const blocks: string[] = []
    if (tags.size) {
      const statements = Array.from(tags, ([tag, values]) => {
        const key = JSON.stringify(tag)
        const items = [...values].filter(value => !value.startsWith('#'))
        const bridges = [...values].filter(value => value.startsWith('#'))
        const additions = items.length ? [`  event.add(${key}, ${JSON.stringify(items)})`] : []
        return additions.concat(bridges.map(value => `  event.add(${key}, ${JSON.stringify(value)})`))
      }).flat()
      blocks.push(["ServerEvents.tags('item', event => {", ...statements, '})'].join('\n'))
    }
    if (plan.customConversions.length || removals.size) {
      const statements = plan.customConversions.map(({ id, inputItem, outputItem, outputCount }) =>
        `  event.shapeless(Item.of(${JSON.stringify(outputItem)}, ${outputCount}), [${JSON.stringify(inputItem)}]).id(${JSON.stringify(id)})`,
      )
      const disabled = Array.from(removals, id => `  event.remove({ id: ${JSON.stringify(id)} })`)
      blocks.push(['ServerEvents.recipes(event => {', ...disabled, ...statements, '})'].join('\n'))
    }
    const files: Record<string, string> = blocks.length
      ? { 'kubejs/server_scripts/matchpatch_generated.js': ['// Generated by Match & Patch', ...blocks].join('\n\n') + '\n' }
      : {}
    for (const { id, recipe, replace } of recipes) {
      if (replace) files[`kubejs/${dataPath(id, modern ? 'recipe' : 'recipes')}`] = json(recipe) + '\n'
    }
    return files
  }

  const files: Record<string, string> = {
    'pack.mcmeta': json({ pack: { pack_format: modern ? 48 : 15, description: plan.packName } }) + '\n',
  }
  for (const [tag, values] of tags) {
    files[dataPath(tag, modern ? 'tags/item' : 'tags/items')] = json({ replace: false, values: [...values].map(id => ({ id, required: false })) }) + '\n'
  }
  for (const id of removals) {
    const loader = modern ? 'neoforge' : 'forge'
    const conditions = modern ? 'neoforge:conditions' : 'conditions'
    files[dataPath(id, modern ? 'recipe' : 'recipes')] = json({ [conditions]: [{ type: `${loader}:false` }] }) + '\n'
  }
  for (const { id, recipe } of recipes) {
    const path = dataPath(id, modern ? 'recipe' : 'recipes')
    if (path in files) throw new Error(`Multiple patches write recipe ${id}.`)
    files[path] = json(recipe) + '\n'
  }
  return files
}
