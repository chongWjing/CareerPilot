import { useId, type SVGProps } from 'react';

type IconProps = SVGProps<SVGSVGElement>;

export function BrandLogo(props: IconProps) {
  const uid = useId().replace(/:/g, '');
  const bgId = `cp-bg-${uid}`;
  const accentId = `cp-accent-${uid}`;
  return (
    <svg viewBox="0 0 128 128" fill="none" aria-hidden="true" {...props}>
      <defs>
        <linearGradient id={bgId} x1="0" y1="0" x2="128" y2="128" gradientUnits="userSpaceOnUse">
          <stop offset="0%" stopColor="#0E1117" />
          <stop offset="100%" stopColor="#192235" />
        </linearGradient>
        <linearGradient id={accentId} x1="76" y1="30" x2="88" y2="74" gradientUnits="userSpaceOnUse">
          <stop offset="0%" stopColor="#38BDF8" />
          <stop offset="100%" stopColor="#2563EB" />
        </linearGradient>
      </defs>
      <rect width="128" height="128" rx="28" fill={`url(#${bgId})`} />
      <rect x="0.75" y="0.75" width="126.5" height="126.5" rx="27.25" stroke="#FFFFFF" strokeOpacity="0.10" strokeWidth="1.5" />
      <path
        d="M 94.67 71.16 A 33.5 33.5 0 1 1 56.84 33.33"
        stroke="#FFFFFF"
        strokeWidth="9.5"
        strokeLinecap="round"
      />
      <polygon points="99,29 55.87,48.09 77.08,50.92" fill="#FFFFFF" />
      <polygon points="99,29 77.08,50.92 79.91,72.13" fill={`url(#${accentId})`} />
    </svg>
  );
}

export function OverviewIcon(props: IconProps) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" {...props}>
      <rect x="3" y="3" width="7.5" height="8" rx="2" />
      <rect x="13.5" y="3" width="7.5" height="5" rx="2" />
      <rect x="13.5" y="11" width="7.5" height="10" rx="2" />
      <rect x="3" y="14" width="7.5" height="7" rx="2" />
    </svg>
  );
}

export function KnowledgeIcon(props: IconProps) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" {...props}>
      <path d="M12 6.5C10 4.8 6.8 4.3 3.5 4.8v14c3.3-.5 6.5 0 8.5 1.7" />
      <path d="M12 6.5c2-1.7 5.2-2.2 8.5-1.7v14c-3.3-.5-6.5 0-8.5 1.7" />
      <line x1="12" y1="6.5" x2="12" y2="20.5" />
    </svg>
  );
}

export function QuestionsIcon(props: IconProps) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" {...props}>
      <rect x="8" y="2.5" width="8" height="3.2" rx="1.2" />
      <rect x="5" y="4.2" width="14" height="17.3" rx="2.2" />
      <path d="M9 13.2l2.2 2.2 4.3-4.4" />
    </svg>
  );
}

export function RunsIcon(props: IconProps) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" {...props}>
      <polyline points="21 12 17.5 12 15 19.5 9 4.5 6.5 12 3 12" />
    </svg>
  );
}

export function EvalIcon(props: IconProps) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" {...props}>
      <line x1="4" y1="20" x2="20" y2="20" />
      <line x1="7" y1="20" x2="7" y2="13" />
      <line x1="12" y1="20" x2="12" y2="7" />
      <line x1="17" y1="20" x2="17" y2="10" />
    </svg>
  );
}

export function LogOutIcon(props: IconProps) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" {...props}>
      <path d="M9.5 20H5.2A1.7 1.7 0 0 1 3.5 18.3V5.7A1.7 1.7 0 0 1 5.2 4h4.3" />
      <polyline points="15.5 16.5 20 12 15.5 7.5" />
      <line x1="20" y1="12" x2="9" y2="12" />
    </svg>
  );
}

export function RefreshIcon(props: IconProps) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" {...props}>
      <path d="M21 12a9 9 0 1 1-2.64-6.36" />
      <polyline points="21 3 21 9 15 9" />
    </svg>
  );
}

export function ArrowRightIcon(props: IconProps) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" {...props}>
      <line x1="5" y1="12" x2="19" y2="12" />
      <polyline points="13 6 19 12 13 18" />
    </svg>
  );
}

export function CheckCircleIcon(props: IconProps) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" {...props}>
      <circle cx="12" cy="12" r="9" />
      <polyline points="8.5 12.2 10.8 14.5 15.8 9.5" />
    </svg>
  );
}

export function CaseReviewIcon(props: IconProps) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" {...props}>
      <path d="M14 2.8H7a2 2 0 0 0-2 2v14.4a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V7.8z" />
      <polyline points="14 2.8 14 7.8 19 7.8" />
      <path d="M8.8 14.2l2.1 2.1 4.3-4.3" />
    </svg>
  );
}
