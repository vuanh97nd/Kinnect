export const games = new Map([
  ['farm', {
    name: 'Nông Trại',
    flag: 'KINNECT_GAME_FARM_ENABLED',
    starterCrop: 'radish',
    crops: new Map([
      ['radish', { name: 'Củ cải', growthMs: 60_000, gold: 5, seedPriceGold: 2 }],
      ['carrot', { name: 'Cà rốt', growthMs: 120_000, gold: 8, seedPriceGold: 3 }],
      ['corn', { name: 'Bắp', growthMs: 180_000, gold: 11, seedPriceGold: 4 }],
      ['wheat', { name: 'Lúa mì', growthMs: 150_000, gold: 9, seedPriceGold: 3 }],
      ['tomato', { name: 'Cà chua', growthMs: 240_000, gold: 15, seedPriceGold: 6 }],
      ['strawberry', { name: 'Dâu tây', growthMs: 300_000, gold: 20, seedPriceGold: 8 }],
      ['pumpkin', { name: 'Bí ngô', growthMs: 420_000, gold: 28, seedPriceGold: 11 }],
      ['watermelon', { name: 'Dưa hấu', growthMs: 600_000, gold: 40, seedPriceGold: 16 }]
    ])
  }],
  ['sky-garden', {
    name: 'Khu Vườn Trên Mây',
    flag: 'KINNECT_GAME_SKY_GARDEN_ENABLED',
    starterCrop: 'cloudberry',
    crops: new Map([
      ['cloudberry', { name: 'Quả mây', growthMs: 90_000, gold: 7, seedPriceGold: 2 }],
      ['sunflower', { name: 'Hoa hướng dương', growthMs: 120_000, gold: 10, seedPriceGold: 4 }],
      ['rose', { name: 'Hoa hồng mây', growthMs: 180_000, gold: 15, seedPriceGold: 6 }],
      ['lavender', { name: 'Hoa oải hương', growthMs: 240_000, gold: 22, seedPriceGold: 9 }],
      ['lotus', { name: 'Hoa sen ngọc', growthMs: 300_000, gold: 30, seedPriceGold: 12 }],
      ['starflower', { name: 'Hoa sao đêm', growthMs: 420_000, gold: 45, seedPriceGold: 18 }]
    ])
  }]
]);

export const farmSlots = [1, 2, 3, 4, 5, 6];

export const farmStations = {
  animal: {
    slotId: 101, id: 'hen', name: 'Chuồng gà', growthMs: 3_600_000,
    inputs: [{ itemId: 'crop:corn', quantity: 1 }],
    outputs: [{ itemId: 'animal:egg', quantity: 1 }]
  },
  craft: {
    slotId: 102, id: 'vegetable_soup', name: 'Máy nấu súp rau củ', growthMs: 1_800_000,
    inputs: [{ itemId: 'crop:radish', quantity: 1 }, { itemId: 'crop:carrot', quantity: 1 }],
    outputs: [{ itemId: 'product:vegetable_soup', quantity: 1 }]
  }
};

export const farmOrders = new Map([
  ['market_radish', {
    name: 'Củ cải cho chợ',
    items: [{ cropId: 'radish', quantity: 1 }], rewardGold: 9, rewardXp: 3
  }],
  ['harvest_basket', {
    name: 'Giỏ rau củ',
    items: [{ cropId: 'carrot', quantity: 1 }, { cropId: 'corn', quantity: 1 }], rewardGold: 20, rewardXp: 7
  }],
  ['tomato_soup_order', {
    name: 'Súp cà chua & lúa mì',
    items: [{ cropId: 'tomato', quantity: 2 }, { cropId: 'wheat', quantity: 1 }], rewardGold: 45, rewardXp: 11
  }],
  ['berry_box', {
    name: 'Hộp dâu tây chín',
    items: [{ cropId: 'strawberry', quantity: 2 }], rewardGold: 48, rewardXp: 12
  }],
  ['grand_harvest', {
    name: 'Đại thu hoạch',
    items: [{ cropId: 'pumpkin', quantity: 1 }, { cropId: 'watermelon', quantity: 1 }], rewardGold: 82, rewardXp: 20
  }]
]);

export const skyTiers = [
  { tier: 1, slotIds: [1, 2, 3, 4], costGold: 0 },
  { tier: 2, slotIds: [5, 6, 7, 8], costGold: 14 },
  { tier: 3, slotIds: [9, 10, 11, 12], costGold: 35 },
  { tier: 4, slotIds: [13, 14, 15, 16], costGold: 75 }
];

export const skyPots = [
  { quality: 'terracotta', qualityLabel: 'Đất nung', effectLabel: 'Thời gian và sản lượng cơ bản', growthPercent: 100, bonusYield: 0, costGold: 0 },
  { quality: 'ceramic', qualityLabel: 'Gốm', effectLabel: 'Giảm 15% thời gian lớn', growthPercent: 85, bonusYield: 0, costGold: 7 },
  { quality: 'silver_cloud', qualityLabel: 'Mây bạc', effectLabel: '+1 nông sản mỗi lần thu', growthPercent: 100, bonusYield: 1, costGold: 14 },
  { quality: 'jade', qualityLabel: 'Ngọc bích', effectLabel: 'Giảm 20% thời gian & +1 sản lượng', growthPercent: 80, bonusYield: 1, costGold: 28 },
  { quality: 'golden_paradise', qualityLabel: 'Vàng Địa Đàng', effectLabel: 'Giảm 30% thời gian & +2 sản lượng', growthPercent: 70, bonusYield: 2, costGold: 55 }
];

export const skyBugBonus = 1;
