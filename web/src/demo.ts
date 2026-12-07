import type { AuditReport } from './types'

const fishTag = 'forge:raw_fishes'
const flourTag = 'forge:flour'
const cornTag = 'forge:crops/corn'
const saltTag = 'forge:salt'

export const DEMO_MODS = [
  { modId: 'aquaculture', name: 'Aquaculture 2', version: '2.5.5' },
  { modId: 'tide', name: 'Tide', version: '1.3.0' },
  { modId: 'farmersdelight', name: "Farmer's Delight", version: '1.2.4' },
  { modId: 'bakery', name: "Let's Do Bakery", version: '1.1.15' },
  { modId: 'biomesoplenty', name: "Biomes O' Plenty", version: '18.0.0' },
  { modId: 'mcw_furniture', name: "Macaw's Furniture", version: '3.3.0' },
]

const item = (id: string) => ({ item: id })
const tag = (id: string) => ({ tag: id })

// Keep complete recipe payloads so rewrites preserve shape and cooking settings.
export const DEMO_RECIPES = {
  'farmersdelight:cooking/fish_stew': {
    type: 'farmersdelight:cooking',
    ingredients: [item('minecraft:cod'), item('minecraft:salmon'), tag('forge:crops/tomato')],
    result: { item: 'farmersdelight:fish_stew', count: 1 },
    container: item('minecraft:bowl'),
    experience: 1.0,
    cookingtime: 200,
    recipe_book_tab: 'meals',
  },
  'farmersdelight:salmon_roll': {
    type: 'minecraft:crafting_shapeless',
    category: 'misc',
    ingredients: [item('minecraft:salmon'), item('minecraft:dried_kelp'), tag('forge:crops/rice')],
    result: { item: 'farmersdelight:salmon_roll', count: 2 },
  },
  'farmersdelight:cooking/vegetable_soup': {
    type: 'farmersdelight:cooking',
    ingredients: [item('farmersdelight:corn'), item('farmersdelight:salt'), item('minecraft:carrot')],
    result: { item: 'farmersdelight:vegetable_soup', count: 1 },
    container: item('minecraft:bowl'),
    experience: 0.35,
    cookingtime: 160,
    recipe_book_tab: 'meals',
  },
  'bakery:bread': {
    type: 'minecraft:crafting_shaped',
    category: 'misc',
    group: 'bakery_bread',
    pattern: ['FFF', ' S '],
    key: { F: item('bakery:flour'), S: item('bakery:salt') },
    result: { item: 'bakery:bread', count: 2 },
    show_notification: true,
  },
  'tide:kelp_roll': {
    type: 'minecraft:crafting_shapeless',
    ingredients: [tag('c:foods/raw_fish'), item('minecraft:dried_kelp'), tag('forge:crops/rice')],
    result: { item: 'tide:kelp_roll', count: 1 },
  },
  'tide:salmon_snack': {
    type: 'minecraft:crafting_shapeless',
    ingredients: [item('minecraft:salmon'), item('minecraft:dried_kelp'), tag('forge:crops/rice')],
    result: { item: 'tide:salmon_snack', count: 1 },
  },
  'bakery:cornbread': {
    type: 'minecraft:crafting_shapeless',
    category: 'misc',
    ingredients: [item('bakery:corn'), item('bakery:flour'), item('minecraft:egg')],
    result: { item: 'bakery:cornbread', count: 2 },
  },
}

type DemoRecipeId = keyof typeof DEMO_RECIPES

const fish = [
  ['aquaculture:atlantic_cod', 'Atlantic Cod', 0.98, 2],
  ['aquaculture:atlantic_halibut', 'Atlantic Halibut', 0.96, 2],
  ['aquaculture:bluegill', 'Bluegill', 0.94, 2],
  ['aquaculture:muskellunge', 'Muskellunge', 0.95, 4],
  ['aquaculture:perch', 'Perch', 0.90, 2],
  ['aquaculture:rainbow_trout', 'Rainbow Trout', 0.97, 2],
  ['tide:trout', 'Trout', 0.97, 2],
  ['tide:bass', 'Bass', 0.93, 2],
  ['tide:carp', 'Carp', 0.92, 3],
  ['tide:catfish', 'Catfish', 0.95, 3],
] as const

const untaggedLookalikes: AuditReport['untaggedLookalikes'] = fish.map(
  ([itemId, displayName, confidence, nutrition]) => ({
    id: `untagged:${itemId}->${fishTag}`,
    itemId,
    modId: itemId.split(':')[0],
    displayName,
    category: 'raw_fish',
    suggestedTag: fishTag,
    confidence,
    reason: 'Edible fish in #minecraft:fishes is missing from #forge:raw_fishes.',
    existingTags: ['minecraft:fishes'],
    isFood: true,
    nutrition,
  }),
)

const recipeMatches: [DemoRecipeId, string, string, string, number][] = [
  ['farmersdelight:cooking/fish_stew', 'minecraft:cod', fishTag, 'raw_fish', 0.96],
  ['farmersdelight:cooking/fish_stew', 'minecraft:salmon', fishTag, 'raw_fish', 0.94],
  ['farmersdelight:salmon_roll', 'minecraft:salmon', fishTag, 'raw_fish', 0.92],
  ['farmersdelight:cooking/vegetable_soup', 'farmersdelight:corn', cornTag, 'corn', 0.91],
  ['farmersdelight:cooking/vegetable_soup', 'farmersdelight:salt', saltTag, 'salt', 0.94],
  ['bakery:bread', 'bakery:flour', flourTag, 'flour', 0.97],
  ['bakery:bread', 'bakery:salt', saltTag, 'salt', 0.93],
  ['bakery:cornbread', 'bakery:corn', cornTag, 'corn', 0.91],
  ['bakery:cornbread', 'bakery:flour', flourTag, 'flour', 0.95],
]

const hardcodedRecipes: AuditReport['hardcodedRecipes'] = recipeMatches.map(
  ([recipeId, hardcodedItem, suggestedTag, category, confidence]) => {
    const recipe = DEMO_RECIPES[recipeId]
    return {
      id: `hardcoded:${recipeId}:${hardcodedItem}`,
      recipeId,
      modId: recipeId.split(':')[0],
      recipeType: recipe.type,
      resultItem: recipe.result.item,
      resultCount: recipe.result.count,
      hardcodedItem,
      suggestedTag,
      category,
      confidence,
      reason: `This recipe requires ${hardcodedItem} and excludes equivalents in #${suggestedTag}.`,
    }
  },
)

const duplicates = (
  normalizedName: string,
  suggestedTag: string,
  variants: [string, string][],
): AuditReport['duplicateGroups'][number] => ({
  id: `dup:${normalizedName}`,
  normalizedName,
  suggestedTag,
  items: variants.map(([id, displayName]) => ({ id, modId: id.split(':')[0], displayName })),
  sharedTags: [],
})

const duplicateGroups = [
  duplicates('flour', flourTag, [
    ['farmersdelight:wheat_flour', 'Wheat Flour'],
    ['bakery:flour', 'Flour'],
  ]),
  duplicates('corn', cornTag, [
    ['farmersdelight:corn', 'Corn'],
    ['bakery:corn', 'Corn'],
  ]),
  duplicates('salt', saltTag, [
    ['farmersdelight:salt', 'Salt'],
    ['bakery:salt', 'Sea Salt'],
  ]),
]

const woods: [string, string, number][] = [
  ['minecraft:oak', 'Oak', 22],
  ['minecraft:spruce', 'Spruce', 22],
  ['biomesoplenty:cherry', 'Cherry', 8],
  ['biomesoplenty:dead', 'Dead', 0],
  ['biomesoplenty:fir', 'Fir', 12],
  ['biomesoplenty:jacaranda', 'Jacaranda', 0],
  ['biomesoplenty:mahogany', 'Mahogany', 0],
  ['biomesoplenty:redwood', 'Redwood', 6],
  ['biomesoplenty:willow', 'Willow', 0],
]

const recipeCollisions: AuditReport['recipeCollisions'] = [{
  id: 'collision:farmersdelight:salmon_roll|tide:salmon_snack',
  recipeA: 'farmersdelight:salmon_roll',
  recipeB: 'tide:salmon_snack',
  modA: 'farmersdelight',
  modB: 'tide',
  recipeType: 'minecraft:crafting_shapeless',
  resultA: 'farmersdelight:salmon_roll',
  resultB: 'tide:salmon_snack',
  conflictingInput: 'minecraft:salmon + minecraft:dried_kelp + farmersdelight:rice',
  reason: 'Both recipes accept this crafting input.',
}]

const brokenTags: AuditReport['brokenTags'] = [{
  id: 'split_namespace:c:foods/raw_fish',
  tag: 'c:foods/raw_fish',
  issueKind: 'split_namespace',
  recipeCount: 1,
  sampleRecipes: ['tide:kelp_roll'],
  suggestedBridgeTag: '#forge:raw_fishes',
  bridgeMemberCount: 2,
  reason: 'The recipe tag uses a different namespace. Bridging it adds members from #forge:raw_fishes.',
}]

export const DEMO_REPORT: AuditReport = {
  mcVersion: '1.20.1',
  loader: 'forge',
  tagNamespace: 'forge',
  summary: {
    modsScanned: DEMO_MODS.length,
    itemsScanned: 1864,
    recipesScanned: 1178,
    untaggedCount: untaggedLookalikes.length,
    hardcodedRecipeCount: hardcodedRecipes.length,
    duplicateGroupCount: duplicateGroups.length,
    woodGapCount: woods.filter(([, , count]) => count === 0).length,
    healthScore: 74,
    collisionCount: recipeCollisions.length,
    brokenTagCount: brokenTags.length,
  },
  untaggedLookalikes,
  hardcodedRecipes,
  duplicateGroups,
  recipeCollisions,
  brokenTags,
  woodMatrix: {
    woodSets: woods.map(([woodId, name]) => ({
      woodId,
      modId: woodId.split(':')[0],
      name,
      plankId: `${woodId}_planks`,
    })),
    decorMods: [{ modId: 'mcw_furniture', name: "Macaw's Furniture" }],
    coverage: Object.fromEntries(woods.map(([woodId, , count]) => [woodId, { mcw_furniture: count }])),
  },
}
