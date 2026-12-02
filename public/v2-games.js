// Call from the game picker and dispose when leaving the selected game.
export async function openGardenGame(host, gameId, options = {}) {
  if (gameId !== "farm" && gameId !== "sky-garden") return;
  const { mountGarden } = await import("./v2-gardens.js");
  if (!options.signal?.aborted) return mountGarden(host, gameId, options);
}
