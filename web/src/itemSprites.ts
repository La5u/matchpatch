type Sprite = [fill: string, path: string][]

// Original 16-pixel silhouettes. Only the item artwork uses color.
const fishSilhouette = 'M1 3h2v1h2v2h2V5h2V4h3v1h2v1h1v4h-1v1h-2v1H9v-1H7v-1H5v2H3v1H1V9h1V7H1z'
const woodFace = 'M1 4h14v9H1z'

const sprites = {
  cod: [
    ['#513e32', fishSilhouette], ['#b88e60', 'M2 5h2v2h4V6h2V5h2v1h2v3H9v1H7V9H4v2H2V9h1V7H2z'],
    ['#e7c696', 'M5 8h9v2h-2v1H9v-1H7V9H5z'], ['#231f1b', 'M12 6h1v1h-1z'],
  ],
  salmon: [
    ['#5b373c', fishSilhouette], ['#628c7e', 'M2 5h2v2h4V6h2V5h2v1h2v3h-3V8H4v3H2V9h1V7H2z'],
    ['#dd826e', 'M5 8h9v2h-2v1H9v-1H7V9H5z'], ['#2b2838', 'M12 6h1v1h-1z'],
  ],
  trout: [
    ['#36443f', fishSilhouette], ['#85a87e', 'M2 5h2v2h4V6h2V5h2v1h2v3H9v1H7V9H4v2H2V9h1V7H2z'],
    ['#d29d9e', 'M5 8h9v1h-2v2H9v-1H7V9H5z'], ['#373c41', 'M9 6h1v1H9zM12 6h1v1h-1zM7 7h1v1H7z'],
  ],
  mushroom: [
    ['#793b34', 'M4 3h2V2h4v1h2v2h2v4h-4v5H6V9H2V5h2z'],
    ['#ca5546', 'M4 4h2V3h4v1h2v2h1v2H3V6h1z'], ['#ffdec6', 'M6 4h2v2H6zM10 5h2v2h-2zM7 9h2v4H7z'],
  ],
  plank: [
    ['#6b4525', woodFace], ['#b8864e', 'M2 5h12v2H2zM2 8h12v2H2zM2 11h12v1H2z'],
    ['#deb078', 'M2 5h4v1H2zM9 5h5v1H9zM5 8h5v1H5zM2 11h6v1H2zM11 11h3v1h-3z'],
  ],
  log: [
    ['#523721', 'M5 1h6v1h2v12h-2v1H5v-1H3V2h2z'],
    ['#8c6036', 'M4 5h2v8H4zM8 5h2v9H8zM11 5h1v7h-1z'],
    ['#c3945b', 'M5 2h6v1h1v2H4V3h1z'], ['#765034', 'M6 3h4v1H6z'],
  ],
  chair: [
    ['#66412a', 'M3 2h3v1h6v6h2v3h-1v3h-2v-3H5v3H3v-4H2V8h1z'],
    ['#be8d5a', 'M4 3h2v5H4zM7 4h4v4H7zM3 9h10v2H3zM4 12h1v2H4zM11 12h1v2h-1z'],
    ['#deb27c', 'M4 9h8v1H4zM7 4h4v1H7z'],
  ],
  table: [
    ['#674529', 'M1 5h14v5h-2v4h-2v-4H5v4H3v-4H1z'],
    ['#b08459', 'M2 6h12v2H2zM4 10h1v3H4zM11 10h1v3h-1z'], ['#dfaf79', 'M2 6h12v1H2z'],
  ],
  door: [
    ['#65452b', 'M4 1h8v14H4z'], ['#bc8854', 'M5 2h6v12H5z'],
    ['#794c2b', 'M6 3h4v4H6zM6 9h4v4H6z'], ['#e4be84', 'M7 4h2v2H7zM5 7h1v1H5zM7 10h2v2H7z'],
  ],
  stew: [
    ['#533626', 'M3 5h10v1h2v4h-1v2h-2v2H4v-2H2v-2H1V6h2z'],
    ['#ad7645', 'M2 7h12v3h-1v2H3v-2H2z'], ['#e2af6b', 'M4 5h8v1h2v2H2V6h2z'],
    ['#977d39', 'M4 6h2v1H4zM8 5h2v2H8z'], ['#b8503e', 'M6 7h2v1H6zM11 6h2v1h-2z'],
  ],
  bowl: [
    ['#5f412e', 'M2 6h12v5h-2v2H4v-2H2z'],
    ['#bd8a52', 'M3 7h10v3h-2v2H5v-2H3z'], ['#785639', 'M4 7h8v1H4z'],
  ],
  flour: [
    ['#7b6955', 'M5 2h6v3h2v3h1v5h-2v1H4v-1H2V8h1V5h2z'],
    ['#d9c6a9', 'M6 3h4v2h2v3h1v4h-2v1H5v-1H3V8h1V5h2z'],
    ['#f8ebd8', 'M5 7h5v1h1v3H5z'], ['#ad845c', 'M5 4h6v1H5z'],
  ],
  egg: [
    ['#9e7f66', 'M6 2h4v1h1v2h1v2h1v5h-1v2H4v-2H3V7h1V5h1V3h1z'],
    ['#e8caa7', 'M6 3h4v2h1v2h1v5h-1v1H5v-1H4V7h1V5h1z'],
    ['#fff0d6', 'M6 5h2v3H7v3H5V8h1z'],
  ],
  milk: [
    ['#41474c', 'M2 3h12v2h1v5h-2v4H3v-4H1V5h1z'],
    ['#b0b8bf', 'M3 4h10v7h-2v2H5v-2H3zM2 6h1v3H2zM13 6h1v3h-1z'],
    ['#fcf9eb', 'M4 5h8v4H4z'], ['#71787c', 'M5 11h6v1H5z'],
  ],
  knife: [
    ['#414347', 'M12 1h3v4h-1v2h-2v2h-2v2H8v2H6v2H2v-3h1v-2h2V8h2V6h2V4h2V2h1z'],
    ['#c6cdd1', 'M12 2h2v3h-1v2h-2v2H9v1H7V8h2V6h2V4h1z'],
    ['#875835', 'M5 10h2v2H5v2H3v-2h2z'],
  ],
  wool: [
    ['#716d71', 'M4 2h8v2h2v9h-2v1H4v-1H2V4h2z'],
    ['#dad6d5', 'M4 3h8v2h1v7h-2v1H5v-1H3V5h1z'],
    ['#fff5ed', 'M4 5h5v1H4zM5 8h4v1H5zM9 6h3v1H9zM8 11h4v1H8z'],
  ],
  bed: [
    ['#624439', 'M1 7h3V5h6v1h5v6h-1v2h-2v-2H4v2H2v-2H1z'],
    ['#c4514f', 'M6 7h8v4H6z'], ['#f0e2d0', 'M2 8h4V6h3v1H6v4H2z'],
    ['#a87148', 'M2 12h2v1H2zM12 12h2v1h-2z'],
  ],
  slab: [
    ['#4c4a4b', 'M1 8l4-3h10v5l-4 3H1z'],
    ['#828283', 'M2 8l4-2h8l-4 2z'], ['#656465', 'M2 9h8v3H2zM11 9l3-2v3l-3 2z'],
  ],
  brick: [
    ['#734638', 'M1 4h14v9H1z'], ['#c2826d', 'M2 5h5v3H2zM8 5h6v3H8zM2 9h3v3H2zM6 9h5v3H6zM12 9h2v3h-2z'],
    ['#e0ad96', 'M2 5h5v1H2zM8 5h6v1H8zM6 9h5v1H6z'],
  ],
  stone: [
    ['#48484b', 'M2 4h2V2h8v2h2v8h-2v2H4v-2H2z'], ['#88858a', 'M4 3h8v2h1v6h-2v2H5v-2H3V5h1z'],
    ['#a8a5a7', 'M4 5h4v2H4zM9 4h2v2H9zM9 9h3v2H9z'], ['#656268', 'M6 8h3v2H6zM4 10h2v1H4z'],
  ],
  chest: [
    ['#4d3524', 'M1 4h2V2h10v2h2v9H1z'], ['#b38340', 'M3 3h10v2h1v3H2V5h1zM2 9h12v3H2z'],
    ['#e4b45c', 'M4 4h8v1H4zM3 9h10v1H3z'], ['#cbc0a6', 'M7 7h2v4H7z'],
  ],
  bread: [
    ['#704020', 'M1 9h2V7h2V5h2V3h5v1h2v2h1v4h-2v2h-2v2H3v-1H1z'],
    ['#c78945', 'M2 10h2V8h2V6h2V4h4v1h2v4h-2v2h-2v2H3v-1H2z'],
    ['#edbd70', 'M5 8h2v2H5zM8 5h2v3H8zM11 5h2v2h-2z'],
  ],
  kelp: [
    ['#374733', 'M3 2h10v2h1v9h-2v1H3v-2H2V4h1z'], ['#788d46', 'M4 3h4v3h3V4h2v8H9v1H4V9H3V5h1z'],
    ['#a1a562', 'M5 4h2v7H5zM9 7h2v4H9z'],
  ],
  roll: [
    ['#334035', 'M3 3h9v1h2v8h-2v2H4v-1H2V5h1z'], ['#688364', 'M3 6h10v5h-2v2H5v-1H3z'],
    ['#e2d4b8', 'M4 4h8v1h1v3h-2v2H5V9H3V6h1z'], ['#c37059', 'M6 5h4v1h1v2H6z'],
  ],
  produce: [
    ['#783c32', 'M4 5h3V2h2v3h3v1h2v6h-2v2H4v-2H2V6h2z'],
    ['#d3774b', 'M4 6h8v1h1v4h-2v2H5v-2H3V7h1z'], ['#759052', 'M6 5h1V3h2v2h2v2H9v1H7V7H5V6h1z'],
  ],
  bottle: [
    ['#596675', 'M6 1h4v5h2v2h1v5h-2v2H5v-2H3V8h1V6h2z'],
    ['#b4d2e0', 'M7 2h2v5h2v2h1v4h-2v1H6v-1H4V9h1V7h2z'],
    ['#7299bc', 'M5 10h6v3H5z'], ['#9b7153', 'M6 1h4v2H6z'],
  ],
  stick: [
    ['#624630', 'M12 2h2v3h-2v2h-2v2H8v2H6v2H4v1H2v-3h2V9h2V7h2V5h2V3h2z'],
    ['#bd9563', 'M12 3h1v1h-2v2H9v2H7v2H5v2H3v-1h2V9h2V7h2V5h2V3z'],
  ],
  tag: [
    ['#555555', 'M2 2h7l5 5v5h-2v2H7L2 9z'], ['#b5b5b5', 'M3 3h6l4 4v5h-2v1H7L3 9z'],
    ['#151515', 'M4 4h2v2H4zM8 7h2v3H8z'],
  ],
} satisfies Record<string, Sprite>

const matches: [RegExp, keyof typeof sprites][] = [
  [/stew|soup/, 'stew'], [/roll|salmon_snack|sushi/, 'roll'], [/salmon/, 'salmon'],
  [/trout|bluegill|perch|bass|carp/, 'trout'], [/cod|fish|halibut|muskellunge|tuna|pike/, 'cod'],
  [/mushroom/, 'mushroom'], [/plank/, 'plank'], [/log|stem|wood$/, 'log'], [/chair|stool|bench/, 'chair'],
  [/table|desk/, 'table'], [/door/, 'door'], [/bowl/, 'bowl'], [/flour|salt|sugar|rice/, 'flour'],
  [/egg/, 'egg'], [/milk|bucket/, 'milk'], [/knife/, 'knife'], [/wool/, 'wool'], [/bed/, 'bed'],
  [/slab/, 'slab'], [/brick/, 'brick'], [/chest|crate/, 'chest'], [/bread/, 'bread'], [/kelp/, 'kelp'],
  [/carrot|tomato|corn|beef|pork/, 'produce'], [/bottle/, 'bottle'], [/stick/, 'stick'],
  [/stone|flint|cobble|ore|rock/, 'stone'],
]

export function itemSprite(id: string): Sprite {
  const name = id.split(':').at(-1)!
  if (id.startsWith('#')) return sprites.tag
  const kind = matches.find(([pattern]) => pattern.test(name))?.[1] ?? 'tag'
  const sprite = sprites[kind]
  if (kind === 'plank') {
    const tint = /birch|bamboo/.test(name) ? ['#88714b', '#c8b37c', '#e7d5a4']
      : /spruce|dark_oak|umbran/.test(name) ? ['#3d291d', '#745131', '#a0794c']
      : /cherry|crimson|jungle/.test(name) ? ['#784641', '#ad7368', '#d9998b']
      : /warped|magic/.test(name) ? ['#29514f', '#438782', '#76b4a9'] : null
    if (tint) return sprite.map(([, path], index) => [tint[index], path])
  }
  return sprite
}
