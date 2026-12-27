StartupEvents.registry('item', event => {
  event.create('mp_tea_leaf').displayName('Test Tea Leaf')
})

// Two different registries deliberately share the same ID. There is no bucket to guess from.
StartupEvents.registry('fluid', event => {
  event.create('mp_tea_leaf').displayName('Test Infusion').noBucket().noBlock()
})
