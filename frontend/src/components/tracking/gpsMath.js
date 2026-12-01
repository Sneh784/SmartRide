const radians = (degrees) => degrees * Math.PI / 180;
const longitudeDelta = (from, to) => ((to - from + 540) % 360) - 180;
const earthRadius = 6371008.8;
const maxVehicleSpeed = 75;
const maxAccuracy = 100;

export function isCoordinate(point) {
  return Number.isFinite(point?.lat) && Math.abs(point.lat) <= 90
    && Number.isFinite(point?.lng) && Math.abs(point.lng) <= 180;
}

export function haversineMeters(from, to) {
  const a = Math.sin(radians(to.lat - from.lat) / 2) ** 2
    + Math.cos(radians(from.lat)) * Math.cos(radians(to.lat))
    * Math.sin(radians(longitudeDelta(from.lng, to.lng)) / 2) ** 2;
  return 2 * earthRadius * Math.asin(Math.sqrt(Math.min(1, Math.max(0, a))));
}

export function bearingDegrees(from, to) {
  const delta = radians(longitudeDelta(from.lng, to.lng));
  return (Math.atan2(
    Math.sin(delta) * Math.cos(radians(to.lat)),
    Math.cos(radians(from.lat)) * Math.sin(radians(to.lat))
      - Math.sin(radians(from.lat)) * Math.cos(radians(to.lat)) * Math.cos(delta),
  ) * 180 / Math.PI + 360) % 360;
}

export function interpolatePosition(from, to, fraction) {
  return {
    lat: from.lat + (to.lat - from.lat) * fraction,
    lng: ((from.lng + longitudeDelta(from.lng, to.lng) * fraction + 540) % 360) - 180,
  };
}

export function acceptPosition(previous, candidate, now = Date.now()) {
  const { accuracy, timestamp, speed, heading } = candidate;
  if (!isCoordinate(candidate) || !Number.isFinite(timestamp) || timestamp > now + 10000
    || !Number.isFinite(accuracy) || accuracy < 0 || accuracy > maxAccuracy
    || (speed != null && (!Number.isFinite(speed) || speed < 0 || speed > maxVehicleSpeed))
    || (previous && (timestamp <= previous.timestamp || now - timestamp > 60000))) return previous;

  const distance = previous ? haversineMeters(previous, candidate) : 0;
  const seconds = previous ? (timestamp - previous.timestamp) / 1000 : 0;
  const uncertainty = previous ? Math.hypot(candidate.accuracy, previous.accuracy) : 0;
  if (previous && Math.max(0, distance - uncertainty) / seconds > maxVehicleSpeed) return previous;

  const measured = Number.isFinite(speed) && accuracy <= 50 ? speed
    : (seconds > 0 && seconds <= 60 && distance > uncertainty ? distance / seconds : null);
  const movingSpeed = measured >= 2 && measured <= maxVehicleSpeed
    ? (previous?.movingSpeed ? previous.movingSpeed * 0.65 + measured * 0.35 : measured)
    : null;
  const direction = Number.isFinite(heading) && heading >= 0 && heading < 360 && movingSpeed
    ? heading
    : (previous && distance > Math.max(5, uncertainty) ? bearingDegrees(previous, candidate) : previous?.direction ?? 0);
  return { ...candidate, movingSpeed, direction };
}

export function routeProgress(position, coordinates, cumulative) {
  const scale = Math.cos(radians(position.lat));
  let best = { offset: Infinity, traveled: 0 };
  for (let index = 1; index < coordinates.length; index++) {
    const from = coordinates[index - 1];
    const to = coordinates[index];
    const x = longitudeDelta(from.lng, to.lng) * scale;
    const y = to.lat - from.lat;
    const lengthSquared = x * x + y * y;
    const fraction = lengthSquared ? Math.max(0, Math.min(1,
      (longitudeDelta(from.lng, position.lng) * scale * x + (position.lat - from.lat) * y) / lengthSquared,
    )) : 0;
    const offset = haversineMeters(position, interpolatePosition(from, to, fraction));
    if (offset < best.offset) {
      best = {
        offset,
        traveled: cumulative[index - 1] + fraction * (cumulative[index] - cumulative[index - 1]),
      };
    }
  }
  const length = cumulative.at(-1);
  return { offset: best.offset, remainingFraction: length > 0 ? 1 - best.traveled / length : 0 };
}

export function estimateSeconds(roadMeters, movingSpeed, providerSeconds) {
  if (!Number.isFinite(roadMeters) || roadMeters < 0) return null;
  if (Number.isFinite(movingSpeed) && movingSpeed >= 2) return roadMeters / movingSpeed;
  return Number.isFinite(providerSeconds) && providerSeconds >= 0 ? providerSeconds : null;
}
