import { useEffect, useRef, useState } from 'react';

interface BackToTopButtonProps {
  disabled?: boolean;
}

const SCROLL_THRESHOLD_PX = 300;
const OVERLAP_MARGIN_PX = 8;
const INTERACTIVE_SELECTOR =
  'main button, main [role="button"], main a[href], main input, main textarea, main select';

function rectsOverlap(a: DOMRect, b: DOMRect, margin: number): boolean {
  return !(
    a.right + margin <= b.left ||
    a.left - margin >= b.right ||
    a.bottom + margin <= b.top ||
    a.top - margin >= b.bottom
  );
}

function hasInteractiveOverlap(buttonEl: HTMLElement): boolean {
  const btnRect = buttonEl.getBoundingClientRect();
  if (btnRect.width === 0 || btnRect.height === 0) {
    return false;
  }

  const vw = window.innerWidth;
  const vh = window.innerHeight;
  const controls = document.querySelectorAll<HTMLElement>(INTERACTIVE_SELECTOR);

  for (const el of controls) {
    if (el === buttonEl) continue;
    const rect = el.getBoundingClientRect();
    if (rect.width <= 1 || rect.height <= 1) continue;
    if (rect.bottom <= 0 || rect.top >= vh || rect.right <= 0 || rect.left >= vw) continue;
    if (rectsOverlap(btnRect, rect, OVERLAP_MARGIN_PX)) {
      if (window.getComputedStyle(el).visibility !== 'hidden') {
        return true;
      }
    }
  }

  return false;
}

export function BackToTopButton({ disabled = false }: BackToTopButtonProps) {
  const buttonRef = useRef<HTMLButtonElement | null>(null);
  const [visible, setVisible] = useState(false);

  useEffect(() => {
    let frameId: number | null = null;

    const evaluate = () => {
      frameId = null;
      const btn = buttonRef.current;
      if (disabled || !btn || window.scrollY <= SCROLL_THRESHOLD_PX) {
        setVisible(false);
        return;
      }
      if (document.activeElement === btn) {
        setVisible(true);
        return;
      }
      setVisible(!hasInteractiveOverlap(btn));
    };

    const scheduleEvaluate = () => {
      if (frameId !== null) return;
      frameId = window.requestAnimationFrame(evaluate);
    };

    evaluate();

    window.addEventListener('scroll', scheduleEvaluate, { passive: true });
    window.addEventListener('resize', scheduleEvaluate, { passive: true });

    const vv = window.visualViewport;
    vv?.addEventListener('resize', scheduleEvaluate, { passive: true });
    vv?.addEventListener('scroll', scheduleEvaluate, { passive: true });

    const mainEl = document.getElementById('main-content');
    const resizeObserver =
      typeof ResizeObserver !== 'undefined' && mainEl
        ? new ResizeObserver(scheduleEvaluate)
        : null;
    if (resizeObserver && mainEl) {
      resizeObserver.observe(mainEl);
    }

    const btn = buttonRef.current;
    btn?.addEventListener('focus', scheduleEvaluate);
    btn?.addEventListener('blur', scheduleEvaluate);

    return () => {
      if (frameId !== null) {
        window.cancelAnimationFrame(frameId);
      }
      window.removeEventListener('scroll', scheduleEvaluate);
      window.removeEventListener('resize', scheduleEvaluate);
      vv?.removeEventListener('resize', scheduleEvaluate);
      vv?.removeEventListener('scroll', scheduleEvaluate);
      resizeObserver?.disconnect();
      btn?.removeEventListener('focus', scheduleEvaluate);
      btn?.removeEventListener('blur', scheduleEvaluate);
    };
  }, [disabled]);

  function handleClick() {
    const prefersReducedMotion =
      typeof window !== 'undefined' &&
      window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
    window.scrollTo({
      top: 0,
      behavior: prefersReducedMotion ? 'auto' : 'smooth',
    });
    const mainEl = document.getElementById('main-content');
    if (mainEl) {
      mainEl.focus({ preventScroll: true });
    }
  }

  return (
    <button
      ref={buttonRef}
      type="button"
      onClick={handleClick}
      aria-label="Scroll back to top"
      aria-hidden={!visible}
      tabIndex={visible ? 0 : -1}
      className={`fixed bottom-[calc(0.75rem+env(safe-area-inset-bottom))] right-[calc(0.75rem+env(safe-area-inset-right))] z-30 inline-flex h-9 items-center gap-1 rounded-full border border-slate-700/90 bg-slate-900/95 px-3 text-xs font-semibold text-slate-100 shadow-lg shadow-slate-950/70 backdrop-blur transition-opacity duration-150 motion-reduce:transition-none hover:border-emerald-500/60 hover:bg-slate-800 hover:text-emerald-200 sm:bottom-[calc(1.25rem+env(safe-area-inset-bottom))] sm:right-[calc(1.25rem+env(safe-area-inset-right))] ${
        visible ? 'opacity-100' : 'pointer-events-none invisible opacity-0'
      }`}
    >
      <svg
        xmlns="http://www.w3.org/2000/svg"
        viewBox="0 0 24 24"
        fill="none"
        stroke="currentColor"
        strokeWidth="2.5"
        strokeLinecap="round"
        strokeLinejoin="round"
        className="h-3.5 w-3.5 shrink-0"
        aria-hidden="true"
      >
        <path d="m18 15-6-6-6 6" />
      </svg>
      <span>Top</span>
    </button>
  );
}
