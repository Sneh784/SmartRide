import { useEffect, useState } from 'react';
import axios from '../../api/axiosInstance';

const path = (id) => `/tracking/bookings/${id}`;

export function useDriverTracking(bookingId) {
  const [status, setStatus] = useState({ bookingId: null, message: '' });
  useEffect(() => {
    if (!bookingId) return undefined;
    if (!navigator.geolocation) return undefined;
    let active = true;
    let watch;
    let registered = false;
    let sending = false;
    let lastSent = 0;
    let previous;
    let position;
    let interval = 5000;
    const setMessage = (message) => setStatus({ bookingId, message });
    const stop = () => {
      active = false;
      if (watch !== undefined) navigator.geolocation.clearWatch(watch);
      if (registered) {
        registered = false;
        axios.post(`${path(bookingId)}/stop`).catch(() => {});
      }
    };
    const send = async () => {
      if (!active || !position || sending || Date.now() - lastSent < interval + 250) return;
      const next = position;
      const age = Date.now() - next.timestamp;
      if (age > 30000) {
        setMessage('GPS signal unavailable. Waiting for a fresh location.');
        return;
      }
      const { latitude, longitude, accuracy, speed, heading } = next.coords;
      const movement = previous ? Math.hypot(
        (latitude - previous.latitude) * 111320,
        (longitude - previous.longitude) * 111320 * Math.cos(latitude * Math.PI / 180),
      ) : Infinity;
      if (previous?.timestamp === next.timestamp || movement < 10 && Date.now() - lastSent < Math.max(15000, interval)) return;
      sending = true;
      lastSent = Date.now();
      try {
        if (!registered) {
          const { data } = await axios.post(`${path(bookingId)}/start`);
          registered = true;
          if (!active) { stop(); return; }
          interval = data.minimumIntervalMs;
        }
        await axios.post(`${path(bookingId)}/location`, {
          latitude, longitude, accuracy, speed, heading, timestamp: new Date(next.timestamp).toISOString(),
        });
        if (active) {
          previous = { latitude, longitude, timestamp: next.timestamp };
          setMessage('Sharing live location while this page is open.');
        }
      } catch (error) {
        if (!active) return;
        if ([401, 403, 404, 409].includes(error.response?.status)) {
          stop();
          setMessage('Location sharing stopped because the trip or session is no longer available.');
        } else {
          setMessage('Location sharing is offline. Retrying when a GPS signal is available.');
        }
      } finally {
        sending = false;
      }
    };
    const onPosition = (reading) => {
      if (!active) return;
      position = reading;
      void send();
    };
    const onPositionError = (error) => {
      position = undefined;
      if (!active) return;
      if (error.code === 1) {
        stop();
        setMessage('GPS permission denied. Enable location access to share your position.');
      } else {
        setMessage('GPS unavailable. Waiting for a signal.');
      }
    };
    const options = { enableHighAccuracy: true, maximumAge: 0, timeout: 15000 };
    watch = navigator.geolocation.watchPosition(onPosition, onPositionError, options);
    const timer = window.setInterval(send, 1000);
    const heartbeat = window.setInterval(() => {
      if (active && position && Date.now() - position.timestamp >= 12000) {
        navigator.geolocation.getCurrentPosition(onPosition, onPositionError, options);
      }
    }, 15000);
    return () => { window.clearInterval(timer); window.clearInterval(heartbeat); stop(); };
  }, [bookingId]);
  if (!bookingId) return '';
  if (!navigator.geolocation) return 'GPS requires a supported browser and a secure connection.';
  return status.bookingId === bookingId ? status.message : 'Waiting for browser GPS permission and a location fix.';
}

export function useTrackingData(url, watchBooking) {
  const [state, setState] = useState({ url: null, data: null, message: '', connected: false });
  useEffect(() => {
    if (!url) return undefined;
    let pending = false;
    let refreshQueued = false;
    const controller = new AbortController();
    const refresh = async () => {
      if (controller.signal.aborted) return;
      if (pending) {
        refreshQueued = true;
        return;
      }
      pending = true;
      try {
        const { data } = await axios.get(url, { signal: controller.signal });
        if (!controller.signal.aborted) setState({ url, data, message: '', connected: true });
      } catch (error) {
        if (controller.signal.aborted) return;
        const hidden = [401, 403, 404].includes(error.response?.status);
        setState((old) => ({
          url, data: !hidden && old.url === url ? old.data : null, connected: false,
          message: hidden ? 'Tracking is unavailable for this trip.' : 'Connection interrupted.',
        }));
      } finally {
        pending = false;
        if (refreshQueued) {
          refreshQueued = false;
          void refresh();
        }
      }
    };
    void refresh();
    const timer = window.setInterval(refresh, 8000);
    const unsubscribe = watchBooking ? subscribeToTracking(watchBooking, refresh) : undefined;
    return () => { controller.abort(); window.clearInterval(timer); unsubscribe?.(); };
  }, [url, watchBooking]);
  return state.url === url ? state : { data: null, message: '', connected: false };
}

function subscribeToTracking(id, refresh) {
  let socket;
  let retry;
  let closed = false;
  let delay = 1000;
  const connect = () => {
    const token = localStorage.getItem('smartRideToken');
    if (closed || !token) return;
    const url = new URL(`${axios.defaults.baseURL.replace(/\/$/, '')}/tracking/socket`, window.location.origin);
    url.protocol = url.protocol === 'https:' ? 'wss:' : 'ws:';
    socket = new WebSocket(url, ['v12.stomp']);
    socket.onopen = () => socket.send(`CONNECT\naccept-version:1.2\nhost:${url.host}\nAuthorization:Bearer ${token}\n\n\0`);
    socket.onmessage = ({ data }) => {
      for (const frame of String(data).split('\0')) {
        if (frame.trimStart().startsWith('CONNECTED\n')) {
          delay = 1000;
          socket.send(`SUBSCRIBE\nid:trip\ndestination:/topic/tracking/${id}\nack:auto\n\n\0`);
          void refresh();
        } else if (frame.trimStart().startsWith('MESSAGE\n')) {
          void refresh();
        }
      }
    };
    socket.onclose = () => {
      if (!closed) {
        retry = window.setTimeout(connect, delay);
        delay = Math.min(delay * 2, 30000);
      }
    };
  };
  connect();
  return () => { closed = true; window.clearTimeout(retry); socket?.close(); };
}
