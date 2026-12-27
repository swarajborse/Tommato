import { useEffect, useRef } from 'react';
import L from 'leaflet';

export interface MapMarker {
  id: string;
  lat: number;
  lng: number;
  kind: 'restaurant' | 'delivery' | 'rider';
  label: string;
}

interface LiveDeliveryMapProps {
  markers: MapMarker[];
  routePoints?: Array<[number, number]>;
  heightClass?: string;
}

function pinHtml(kind: MapMarker['kind']): string {
  if (kind === 'rider') {
    return `<div style="display:flex;align-items:center;justify-content:center;width:30px;height:30px;border-radius:9999px;background:#e23744;border:3px solid #fff;box-shadow:0 2px 6px rgba(15,23,42,.35);color:#fff;font-size:12px;font-weight:700;">R</div>`;
  }
  if (kind === 'restaurant') {
    return `<div style="display:flex;align-items:center;justify-content:center;width:28px;height:28px;border-radius:8px;background:#0f172a;border:2px solid #fff;box-shadow:0 2px 6px rgba(15,23,42,.3);color:#fff;font-size:11px;font-weight:700;">K</div>`;
  }
  return `<div style="display:flex;align-items:center;justify-content:center;width:26px;height:26px;border-radius:9999px;background:#10b981;border:2px solid #fff;box-shadow:0 2px 6px rgba(15,23,42,.3);color:#fff;font-size:11px;font-weight:700;">D</div>`;
}

export function LiveDeliveryMap({
  markers,
  routePoints,
  heightClass = 'h-72',
}: LiveDeliveryMapProps) {
  const containerRef = useRef<HTMLDivElement | null>(null);
  const mapRef = useRef<L.Map | null>(null);
  const layerRef = useRef<L.LayerGroup | null>(null);
  const fittedRef = useRef<string>('');

  useEffect(() => {
    if (!containerRef.current || mapRef.current) return;
    const map = L.map(containerRef.current, {
      center: [19.8762, 75.3433],
      zoom: 13,
      zoomControl: true,
    });
    L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png', {
      attribution: '&copy; OpenStreetMap contributors',
      maxZoom: 19,
    }).addTo(map);
    layerRef.current = L.layerGroup().addTo(map);
    mapRef.current = map;

    return () => {
      map.remove();
      mapRef.current = null;
      layerRef.current = null;
    };
  }, []);

  useEffect(() => {
    const map = mapRef.current;
    const layer = layerRef.current;
    if (!map || !layer) return;

    layer.clearLayers();

    const validMarkers = markers.filter(
      (m) => Number.isFinite(m.lat) && Number.isFinite(m.lng)
    );

    if (routePoints && routePoints.length >= 2) {
      L.polyline(routePoints, {
        color: '#e23744',
        weight: 3,
        dashArray: '6, 6',
        opacity: 0.75,
      }).addTo(layer);
    }

    for (const marker of validMarkers) {
      const icon = L.divIcon({
        html: pinHtml(marker.kind),
        className: 'tomato-map-pin',
        iconSize: [30, 30],
        iconAnchor: [15, 15],
      });
      const popupContent = document.createElement('div');
      const titleEl = document.createElement('strong');
      titleEl.style.fontSize = '12px';
      titleEl.textContent = marker.label;
      const br = document.createElement('br');
      const coordsEl = document.createElement('span');
      coordsEl.style.fontSize = '11px';
      coordsEl.style.color = '#475569';
      coordsEl.textContent = `${marker.lat.toFixed(4)}, ${marker.lng.toFixed(4)}`;
      popupContent.append(titleEl, br, coordsEl);

      L.marker([marker.lat, marker.lng], { icon })
        .bindPopup(popupContent)
        .addTo(layer);
    }

    if (validMarkers.length > 0) {
      const key = validMarkers.map((m) => m.id).sort().join('|');
      if (key !== fittedRef.current) {
        fittedRef.current = key;
        if (validMarkers.length === 1) {
          map.setView([validMarkers[0].lat, validMarkers[0].lng], 14);
        } else {
          const bounds = L.latLngBounds(validMarkers.map((m) => [m.lat, m.lng] as [number, number]));
          map.fitBounds(bounds, { padding: [36, 36], maxZoom: 15 });
        }
      }
    }
  }, [markers, routePoints]);

  return (
    <div className="overflow-hidden rounded-lg border border-slate-200 bg-slate-100">
      <div ref={containerRef} className={`${heightClass} w-full`} />
      <div className="flex flex-wrap items-center gap-4 border-t border-slate-200 bg-white px-3 py-2 text-[11px] text-slate-600">
        {markers.some((m) => m.kind === 'restaurant') && (
          <span className="inline-flex items-center gap-1.5">
            <span className="inline-block h-2.5 w-2.5 rounded-sm bg-slate-900" /> Kitchen (K)
          </span>
        )}
        {markers.some((m) => m.kind === 'rider') && (
          <span className="inline-flex items-center gap-1.5">
            <span className="inline-block h-2.5 w-2.5 rounded-full bg-tomato-500" /> Rider (R)
          </span>
        )}
        {markers.some((m) => m.kind === 'delivery') && (
          <span className="inline-flex items-center gap-1.5">
            <span className="inline-block h-2.5 w-2.5 rounded-full bg-emerald-500" /> Delivery (D)
          </span>
        )}
        {markers.length === 0 && (
          <span className="text-slate-400">No coordinates available yet</span>
        )}
      </div>
    </div>
  );
}
