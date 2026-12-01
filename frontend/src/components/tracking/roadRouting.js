import { haversineMeters, isCoordinate } from './gpsMath';

const demoRouting = 'https://router.project-osrm.org';
const demoGeocoding = 'https://nominatim.openstreetmap.org';
const routingBase = (import.meta.env.VITE_OSRM_BASE_URL || (import.meta.env.DEV ? demoRouting : '')).replace(/\/+$/, '');
const geocodingBase = (import.meta.env.VITE_GEOCODING_BASE_URL || (import.meta.env.DEV ? demoGeocoding : '')).replace(/\/+$/, '');
export const tileUrl = import.meta.env.VITE_OSM_TILE_URL || 'https://tile.openstreetmap.org/{z}/{x}/{y}.png';
const geocodes = new Map();
const providerQueues = new Map();

function fetchJson(url, signal, publicService) {
  const fetchData = async () => {
    signal?.throwIfAborted();
    const response = await fetch(url, { signal: AbortSignal.any([signal, AbortSignal.timeout(12000)].filter(Boolean)) });
    if (!response.ok) throw new Error(`Provider returned HTTP ${response.status}`);
    return response.json();
  };
  if (!publicService) return fetchData();
  const origin = new URL(url).origin;
  const queue = providerQueues.get(origin) || { nextRequest: 0, tail: Promise.resolve() };
  providerQueues.set(origin, queue);
  const request = queue.tail.then(async () => {
    await new Promise((resolve) => setTimeout(resolve, Math.max(0, queue.nextRequest - Date.now())));
    signal?.throwIfAborted();
    queue.nextRequest = Date.now() + 1100;
    return fetchData();
  });
  queue.tail = request.catch(() => {});
  return request;
}

export async function geocode(address, signal) {
  const value = address?.trim();
  if (!value) return null;
  const coordinates = /^(-?\d+(?:\.\d+)?),\s*(-?\d+(?:\.\d+)?)$/.exec(value);
  if (coordinates) {
    const point = { lat: Number(coordinates[1]), lng: Number(coordinates[2]) };
    return isCoordinate(point) ? point : null;
  }
  if (!geocodingBase) throw new Error('Configure the address geocoding service.');
  if (geocodes.has(value)) return geocodes.get(value);
  const query = new URLSearchParams({ q: value, format: 'jsonv2', limit: '1' });
  const rows = await fetchJson(`${geocodingBase}/search?${query}`, signal, geocodingBase === demoGeocoding);
  const point = rows[0] ? { lat: Number(rows[0].lat), lng: Number(rows[0].lon) } : null;
  if (!isCoordinate(point)) throw new Error('An address could not be located.');
  if (geocodes.size >= 200) geocodes.delete(geocodes.keys().next().value);
  geocodes.set(value, point);
  return point;
}

export async function roadRoutes(from, to, signal) {
  if (!routingBase) throw new Error('Configure the OSRM routing service.');
  const points = [from, to].map(({ lat, lng }) => `${lng},${lat}`).join(';');
  const data = await fetchJson(`${routingBase}/route/v1/driving/${points}?geometries=geojson&overview=full&alternatives=true`,
    signal, routingBase === demoRouting);
  const routes = (data.routes || []).flatMap((route) => {
    const coordinates = route.geometry?.coordinates?.map(([lng, lat]) => ({ lat, lng }));
    if (coordinates?.length < 2 || !coordinates?.every(isCoordinate)
      || !Number.isFinite(route.distance) || route.distance < 0
      || !Number.isFinite(route.duration) || route.duration < 0) return [];
    const cumulative = [0];
    for (let index = 1; index < coordinates.length; index++) {
      cumulative.push(cumulative[index - 1] + haversineMeters(coordinates[index - 1], coordinates[index]));
    }
    return [{ coordinates, cumulative, distance: route.distance, duration: route.duration }];
  });
  if (data.code !== 'Ok' || !routes.length) throw new Error('No road route was found.');
  return routes;
}
