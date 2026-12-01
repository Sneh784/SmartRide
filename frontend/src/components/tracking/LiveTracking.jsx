import { useEffect, useMemo, useRef, useState } from 'react';
import { divIcon } from 'leaflet';
import { MapContainer, Marker, Polyline, TileLayer, Tooltip, useMap } from 'react-leaflet';
import 'leaflet/dist/leaflet.css';
import { acceptPosition, estimateSeconds, haversineMeters, interpolatePosition, routeProgress } from './gpsMath';
import { geocode, roadRoutes, tileUrl } from './roadRouting';
import { useTrackingData } from './useTracking';

const pickupRadius = 50;
const routeRefreshMs = 30000;
const pickupIcon = divIcon({ className: '', html: '<span class="grid size-8 place-items-center rounded-full border-2 border-white bg-[#172033] font-bold text-white shadow">P</span>', iconSize: [32, 32], iconAnchor: [16, 16] });
const destinationIcon = divIcon({ className: '', html: '<span class="grid size-8 place-items-center rounded-full border-2 border-white bg-[#FF6B00] font-bold text-white shadow">D</span>', iconSize: [32, 32], iconAnchor: [16, 16] });
const vehicleIcon = divIcon({ className: '', html: '<span class="grid size-10 place-items-center rounded-full border-2 border-white bg-[#FF6B00] text-white shadow-lg"><span data-vehicle-heading class="inline-flex flex-col items-center leading-none"><span>▲</span><span>🚘</span></span></span>', iconSize: [40, 40], iconAnchor: [20, 20] });
const emptyRoutes = { routes: [], loading: false, error: '' };

function useVehiclePosition(trip) {
  const [position, setPosition] = useState(null);
  const { latitude, longitude, accuracy, speed, heading, recorded_at: recordedAt } = trip;
  useEffect(() => {
    const timestamp = Date.parse(recordedAt);
    setPosition((previous) => acceptPosition(previous, { lat: latitude, lng: longitude, accuracy, speed, heading, timestamp }));
  }, [latitude, longitude, accuracy, speed, heading, recordedAt]);
  return position;
}

function useReroute(target, position, enabled, index, baseline, now, errorMessage) {
  const [state, setState] = useState(emptyRoutes);
  const request = useRef(null);
  const lastAttempt = useRef(0);
  const selected = state.routes[index] || state.routes[0] || baseline;
  const progress = useMemo(() => position && selected
    ? routeProgress(position, selected.coordinates, selected.cumulative) : null, [position, selected]);

  useEffect(() => () => { request.current?.abort(); request.current = null; }, [target, enabled]);
  useEffect(() => {
    if (!position || !enabled || !target || request.current || now - lastAttempt.current < routeRefreshMs) return;
    if (progress && progress.offset <= Math.max(75, position.accuracy * 1.5)) return;
    const controller = new AbortController();
    request.current = controller;
    lastAttempt.current = now;
    setState((previous) => ({ ...previous, loading: true, error: '' }));
    roadRoutes(position, target, controller.signal).then((routes) => {
      if (!controller.signal.aborted) setState({ routes, loading: false, error: '' });
    }).catch(() => {
      if (!controller.signal.aborted) setState((previous) => ({ ...previous, loading: false, error: errorMessage }));
    }).finally(() => {
      if (request.current === controller) request.current = null;
    });
  }, [position, enabled, target, progress, now, errorMessage]);
  return { ...state, selected, progress };
}

function useRoadPlan(pickupAddress, destinationAddress, position, live) {
  const [stops, setStops] = useState({ pickup: null, destination: null, loading: true, error: '' });
  const [onward, setOnward] = useState(emptyRoutes);
  const { pickup, destination } = stops;

  useEffect(() => {
    const controller = new AbortController();
    Promise.allSettled([geocode(pickupAddress, controller.signal), geocode(destinationAddress, controller.signal)])
      .then(([start, end]) => {
        if (controller.signal.aborted) return;
        const pickup = start.value || null;
        const destination = end.value || null;
        setStops({ pickup, destination, loading: false,
          error: !pickup || !destination ? 'A booking address could not be located on the map.' : '' });
      });
    return () => controller.abort();
  }, [pickupAddress, destinationAddress]);

  useEffect(() => {
    if (!pickup || !destination) return undefined;
    const controller = new AbortController();
    setOnward((previous) => ({ ...previous, loading: true, error: '' }));
    roadRoutes(pickup, destination, controller.signal).then((routes) => {
      if (!controller.signal.aborted) setOnward({ routes, loading: false, error: '' });
    }).catch(() => {
      if (!controller.signal.aborted) setOnward((previous) => ({ ...previous, loading: false, error: 'Pickup-to-destination route is unavailable.' }));
    });
    return () => controller.abort();
  }, [pickup, destination]);

  const [pickedUp, setPickedUp] = useState(false);
  const nearPickup = Boolean(position && pickup && live && haversineMeters(position, pickup) <= pickupRadius);
  useEffect(() => { if (nearPickup) setPickedUp(true); }, [nearPickup]);
  const reachedPickup = pickedUp || nearPickup;

  return { stops, onward, reachedPickup };
}

function VehicleMarker({ position }) {
  const marker = useRef(null);
  useEffect(() => {
    const pin = marker.current;
    if (!pin || !position) return undefined;
    const from = pin.getLatLng();
    const heading = pin.getElement()?.querySelector('[data-vehicle-heading]');
    if (heading) heading.style.transform = `rotate(${position.direction}deg)`;
    if (window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
      pin.setLatLng(position);
      return undefined;
    }
    const start = performance.now();
    let frame;
    const animate = (time) => {
      const progress = Math.min(1, (time - start) / 650);
      pin.setLatLng(progress === 1 ? position : interpolatePosition(from, position, progress));
      if (progress < 1) frame = requestAnimationFrame(animate);
    };
    frame = requestAnimationFrame(animate);
    return () => cancelAnimationFrame(frame);
  }, [position]);

  // Keep Leaflet's initial position stable so React does not jump ahead of the animation.
  const [initial] = useState(position);
  return <Marker ref={marker} position={initial} icon={vehicleIcon} zIndexOffset={1000} title="Driver vehicle">
    <Tooltip>Driver vehicle</Tooltip>
  </Marker>;
}

function Viewport({ bounds, follow, position }) {
  const map = useMap();
  useEffect(() => {
    if (bounds.length === 1) map.setView(bounds[0], 15);
    else if (bounds.length) map.fitBounds(bounds, { padding: [30, 30], maxZoom: 16 });
  }, [map, bounds]);
  useEffect(() => {
    if (follow && position) map.panTo(position);
  }, [map, follow, position]);
  return null;
}

function RouteOptions({ title, routes, selected, onSelect }) {
  if (routes.length <= 1) return null;
  return <label className="flex flex-wrap items-center gap-2 text-sm font-semibold">
    {title}
    <select aria-label={title} className="rounded-lg border border-slate-300 bg-white p-2" value={routes[selected] ? selected : 0}
      onChange={(event) => onSelect(Number(event.target.value))}>
      {routes.map((route, index) => <option key={index} value={index}>
        {index === 0 ? 'Recommended' : `Alternative ${index}`} · {(route.distance / 1000).toFixed(1)} km
      </option>)}
    </select>
  </label>;
}

function TripMap({ trip, connected, now }) {
  const position = useVehiclePosition(trip);
  const live = Boolean(connected && trip.sharing && position && now - position.timestamp < 30000);
  const [follow, setFollow] = useState(false);
  const [approachIndex, setApproachIndex] = useState(0);
  const [onwardIndex, setOnwardIndex] = useState(0);
  const { stops, onward, reachedPickup } = useRoadPlan(trip.pickup_location, trip.return_location, position, live);
  const { pickup, destination } = stops;
  const approach = useReroute(pickup, position, live && !reachedPickup, approachIndex, null, now, 'Driver-to-pickup route is unavailable.');
  const plannedOnward = onward.routes[onwardIndex] || onward.routes[0];
  const onwardUpdate = useReroute(destination, position, live && reachedPickup, onwardIndex, plannedOnward, now, 'Updated route to destination is unavailable.');
  const onwardOptions = onwardUpdate.routes.length ? onwardUpdate.routes : onward.routes;
  const selectedApproach = approach.selected;
  const selectedOnward = onwardUpdate.selected;
  const activeProgress = reachedPickup ? onwardUpdate.progress : approach.progress;
  const remainingFirstLeg = live && activeProgress && activeProgress.offset <= Math.max(75, position.accuracy * 1.5)
    ? activeProgress.remainingFraction : null;
  const activeRoute = reachedPickup ? selectedOnward : selectedApproach;
  const remainingMeters = remainingFirstLeg != null && activeRoute && selectedOnward
    ? activeRoute.distance * remainingFirstLeg + (reachedPickup ? 0 : selectedOnward.distance) : null;
  const duration = remainingMeters != null
    ? estimateSeconds(activeRoute.distance * remainingFirstLeg, position.movingSpeed, activeRoute.duration * remainingFirstLeg)
      + (reachedPickup ? 0 : selectedOnward.duration)
    : null;
  const [firstPosition, setFirstPosition] = useState(null);
  useEffect(() => { if (position) setFirstPosition((first) => first || position); }, [position]);
  const bounds = useMemo(() => [
    ...[pickup, destination, firstPosition].filter(Boolean),
    ...(selectedApproach?.coordinates || []), ...(selectedOnward?.coordinates || []),
  ], [pickup, destination, firstPosition, selectedApproach, selectedOnward]);

  return <div className="space-y-3">
    <div className="flex flex-wrap items-center gap-2 text-sm">
      <span role="status" className={`rounded-full px-3 py-1 font-semibold ${live ? 'bg-emerald-100 text-emerald-800' : 'bg-slate-200 text-[#172033]'}`}>
        {live ? 'Live' : connected ? 'Offline' : 'Reconnecting'}
      </span>
      {position && <span>Last location update · {new Date(position.timestamp).toLocaleString()}</span>}
    </div>
    {remainingMeters != null && <div className="flex flex-wrap gap-x-6 gap-y-1 rounded-xl bg-white p-3 text-sm">
      <strong>{(remainingMeters / 1000).toFixed(1)} km remaining by road</strong>
      {duration != null && <span>Approximate ETA · {Math.ceil(duration / 60)} min</span>}
    </div>}
    {bounds.length > 0 && <div role="region" aria-label="OpenStreetMap live trip map" className="relative isolate overflow-hidden rounded-xl border border-slate-200">
      <MapContainer center={bounds[0]} zoom={14} scrollWheelZoom={false} className="h-72 w-full sm:h-96">
        <TileLayer url={tileUrl} attribution='&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors' />
        <Viewport bounds={bounds} follow={follow} position={position} />
        {[...approach.routes, ...onwardOptions].filter((route) => route !== selectedApproach && route !== selectedOnward)
          .map((route, index) => <Polyline key={index} positions={route.coordinates} pathOptions={{ color: '#94a3b8', opacity: 0.65, weight: 4 }} />)}
        {onwardUpdate.routes.length > 0 && plannedOnward && <Polyline positions={plannedOnward.coordinates} pathOptions={{ color: '#64748b', opacity: 0.6, weight: 3, dashArray: '6 8' }} />}
        {selectedApproach && <Polyline positions={selectedApproach.coordinates} pathOptions={{ color: '#FF6B00', weight: 6 }} />}
        {selectedOnward && <Polyline positions={selectedOnward.coordinates} pathOptions={{ color: '#172033', weight: 6 }} />}
        {pickup && <Marker position={pickup} icon={pickupIcon} title="Pickup"><Tooltip>Pickup</Tooltip></Marker>}
        {destination && <Marker position={destination} icon={destinationIcon} title="Destination"><Tooltip>Destination</Tooltip></Marker>}
        {position && <VehicleMarker position={position} />}
      </MapContainer>
    </div>}
    <div className="flex flex-wrap items-center gap-3 text-sm">
      {position && <label className="flex items-center gap-2"><input type="checkbox" checked={follow} onChange={(event) => setFollow(event.target.checked)} /> Follow vehicle</label>}
      <RouteOptions title="Driver to pickup" routes={approach.routes} selected={approachIndex} onSelect={setApproachIndex} />
      <RouteOptions title={onwardUpdate.routes.length ? 'Driver to destination' : 'Pickup to destination'} routes={onwardOptions} selected={onwardIndex} onSelect={setOnwardIndex} />
    </div>
    {(stops.loading || onward.loading || (live && (reachedPickup ? onwardUpdate.loading : approach.loading))) && <p role="status" className="text-sm">Loading road route…</p>}
    {[stops.error, reachedPickup ? onwardUpdate.error : approach.error, onward.error].filter(Boolean).map((error) => <p key={error} role="status" className="text-sm text-amber-800">{error}</p>)}
    {!position && <p className="text-sm">Waiting for an accurate GPS reading.</p>}
  </div>;
}

export function BookingLiveTracking({ bookingId }) {
  const { data: trip, connected, message } = useTrackingData(`/tracking/bookings/${bookingId}/current`, bookingId);
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    const timer = window.setInterval(() => setNow(Date.now()), 1000);
    return () => window.clearInterval(timer);
  }, []);
  return <section className="space-y-3 rounded-xl border border-slate-200 bg-[#F5F7FA] p-4 text-[#172033]">
    <h3 className="font-bold">Live tracking</h3>
    {message && <p role="status" className="text-sm">{message}</p>}
    {trip && <>
      <p className="text-sm">{trip.driver_name} · {trip.status}</p>
      <p className="text-sm">{trip.vehicle_name} · {trip.registration_number}</p>
      <p className="text-sm">Pickup · {trip.pickup_location || 'Location unavailable'}</p>
      <p className="text-sm">Destination · {trip.return_location || 'Location unavailable'}</p>
      <TripMap key={`${bookingId}-${trip.pickup_location}-${trip.return_location}`} trip={trip} connected={connected} now={now} />
    </>}
  </section>;
}

export function FleetLiveTracking() {
  const { data, message } = useTrackingData('/tracking/fleet/active');
  const [selected, setSelected] = useState(null);
  const selectedTrip = data?.find((trip) => trip.booking_id === selected);
  return <section className="space-y-4">
    <h1 className="text-2xl font-bold">Live Tracking</h1>
    {message && <p role="status">{message}</p>}
    {data?.length === 0 && <p>No active driver trips.</p>}
    <ul className="grid gap-3 md:grid-cols-2">
      {data?.map((trip) => <li key={trip.booking_id}>
        <button type="button" aria-pressed={selected === trip.booking_id} onClick={() => setSelected(trip.booking_id)} className="w-full space-y-1 rounded-xl border border-slate-200 bg-white p-4 text-left hover:border-orange-500 aria-pressed:border-orange-500">
          <p className="font-bold">#{trip.booking_id} · {trip.vehicle_name} · {trip.registration_number}</p>
          <p className="text-sm">{trip.customer_name} · {trip.driver_name} · {trip.status}</p>
          <p className="text-sm">{trip.recorded_at ? `Last GPS update ${new Date(trip.recorded_at).toLocaleString()}` : 'Waiting for GPS'}</p>
        </button>
      </li>)}
    </ul>
    {selectedTrip && <BookingLiveTracking key={selected} bookingId={selected} />}
  </section>;
}
