import { useState } from 'react';
import { CarFront } from 'lucide-react';
import { vehicleName } from './rental';

export default function RentalVehiclePhoto({ vehicle, className }) {
  const [failedImage, setFailedImage] = useState(null);
  const path = vehicle.imageurl || vehicle.imageUrl;
  const image = path ? new URL(path, import.meta.env.VITE_API_BASE_URL || 'http://localhost:8080/api/v1').href : null;

  return <div className={`flex items-center justify-center overflow-hidden rounded-2xl bg-orange-50 text-orange-600 ${className}`}>
    {image && image !== failedImage
      ? <img src={image} alt={vehicleName(vehicle)} onError={() => setFailedImage(image)} className="h-full w-full object-cover" />
      : <CarFront size={68} strokeWidth={1.2} aria-hidden="true" />}
  </div>;
}
