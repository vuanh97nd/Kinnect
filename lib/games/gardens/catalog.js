export const games = new Map([
  ['farm', {
    name: 'Nông Trại',
    flag: 'KINNECT_GAME_FARM_ENABLED',
    starterCrop: 'radish',
    crops: new Map([
      ['radish', { name: 'Củ cải', growthMs: 60_000, gold: 5, seedPriceGold: 2 }],
      ['carrot', { name: 'Cà rốt', growthMs: 120_000, gold: 8, seedPriceGold: 3 }],
      ['corn', { name: 'Bắp', growthMs: 180_000, gold: 11, seedPriceGold: 4 }]
    ])
  }],
  ['sky-garden', {
    name: 'Khu Vườn Trên Mây',
    flag: 'KINNECT_GAME_SKY_GARDEN_ENABLED',
    starterCrop: 'cloudberry',
    crops: new Map([
      ['cloudberry', { name: 'Quả mây', growthMs: 90_000, gold: 7 }]
    ])
  }]
]);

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
  }]
]);

export const skyTiers = [
  { tier: 1, slotIds: [1, 2], costGold: 0 },
  { tier: 2, slotIds: [3, 4], costGold: 14 }
];

export const skyPots = [
  { quality: 'terracotta', qualityLabel: 'Đất nung', effectLabel: 'Thời gian và sản lượng cơ bản', growthPercent: 100, bonusYield: 0, costGold: 0 },
  { quality: 'ceramic', qualityLabel: 'Gốm', effectLabel: 'Giảm 15% thời gian lớn', growthPercent: 85, bonusYield: 0, costGold: 7 },
  { quality: 'silver_cloud', qualityLabel: 'Mây bạc', effectLabel: '+1 nông sản mỗi lần thu', growthPercent: 100, bonusYield: 1, costGold: 14 }
];

export const skyBugBonus = 1;
