export interface UntaggedFinding {
  id: string
  itemId: string
  modId: string
  displayName: string
  category: string
  suggestedTag: string
  confidence: number
  reason: string
  existingTags: string[]
  isFood: boolean
  nutrition: number
}

export interface HardcodedRecipeFinding {
  rewritable?: boolean
  duplicateGroupId?: string | null
  id: string
  recipeId: string
  modId: string
  recipeType: string
  resultItem: string
  resultCount: number
  hardcodedItem: string
  suggestedTag: string
  category: string
  confidence: number
  reason: string
}

export interface DuplicateGroup {
  id: string
  normalizedName: string
  suggestedTag: string
  items: { id: string; modId: string; displayName: string }[]
  sharedTags: string[]
}

export interface WoodMatrix {
  woodSets: { woodId: string; modId: string; name: string; plankId: string }[]
  decorMods: { modId: string; name: string }[]
  coverage: Record<string, Record<string, number>>
}

export interface RecipeCollisionFinding {
  id: string
  recipeA: string
  recipeB: string
  modA: string
  modB: string
  recipeType: string
  resultA: string
  resultB: string
  conflictingInput: string
  reason: string
}

export interface BrokenTagFinding {
  id: string
  tag: string
  issueKind: 'split_namespace' | 'empty_tag'
  recipeCount: number
  sampleRecipes: string[]
  suggestedBridgeTag?: string
  bridgeMemberCount: number
  reason: string
}

export interface AuditReport {
  mcVersion: string
  loader: string
  tagNamespace: string
  summary: {
    modsScanned: number
    itemsScanned: number
    recipesScanned: number
    untaggedCount: number
    hardcodedRecipeCount: number
    duplicateGroupCount: number
    woodGapCount: number
    healthScore: number
    collisionCount: number
    brokenTagCount: number
  }
  untaggedLookalikes: UntaggedFinding[]
  hardcodedRecipes: HardcodedRecipeFinding[]
  duplicateGroups: DuplicateGroup[]
  woodMatrix: WoodMatrix
  recipeCollisions: RecipeCollisionFinding[]
  brokenTags: BrokenTagFinding[]
  warnings?: string[]
}

export interface PatchPlan {
  mcVersion: string
  loader: string
  packName: string
  tagAdditions: { tag: string; items: string[] }[]
  recipeRewrites: {
    recipeId: string
    fromItem: string
    toTag: string
    outputCountOverride: number | null
  }[]
  recipeRemovals: string[]
  customConversions: {
    id: string
    inputItem: string
    outputItem: string
    outputCount: number
  }[]
}

export interface HealthResponse {
  status: 'ok'
  mcVersion: string
  loader: string
  canApply: boolean
  kubejsInstalled: boolean
  availableTargets: ApplyTarget[]
}

export interface ApplyTarget {
  id: string
  label: string
  path: string
}

export interface ApplyState {
  plan: PatchPlan | null
  canUndo: boolean
  activeTarget: string | null
  format: ExportFormat | null
  kubejsInstalled: boolean
  availableTargets: ApplyTarget[]
}

interface VerificationCount {
  requested: number
  confirmed: number
}

export interface ApplyResult {
  ok: boolean
  writtenFiles: string[]
  reloaded: boolean
  warnings: string[]
  verification: {
    tagAdditions: VerificationCount
    recipeRemovals: VerificationCount
    recipeRewrites: VerificationCount
    conversions: VerificationCount
    unconfirmed: string[]
  } | null
}

export interface ManualPatch {
  tagAdditions: { tag: string; item: string }[]
  recipeRewrites: PatchPlan['recipeRewrites']
  recipeRemovals: PatchPlan['recipeRemovals']
}

export type ExportFormat = 'datapack' | 'kubejs'

export interface SnapshotItem {
  id: string
  modId: string
  displayName: string
  isFood: boolean
  nutrition: number
  saturation: number
  isBlockItem: boolean
  tags: string[]
}

export interface SnapshotRecipe {
  id: string
  modId: string
  type: string
  resultItem: string
  resultCount: number
  ingredients: { kind: string; value: string; count: number }[]
  rawJson?: string | null
  rewritable?: boolean
}

export interface RegistrySnapshot {
  mcVersion: string
  loader: string
  tagNamespace: string
  generatedAt: string
  mods: { modId: string; name: string; version: string }[]
  items: SnapshotItem[]
  tags: Record<string, string[]>
  recipes: SnapshotRecipe[]
}
