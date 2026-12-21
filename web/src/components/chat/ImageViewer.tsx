"use client";

import Image from "next/image";
import { useCallback, useEffect, useState } from "react";
import {
  ArrowLeft,
  ArrowRight,
  Download,
  X,
  ZoomIn,
  ZoomOut,
} from "lucide-react";

export type ImageViewerItem = {
  operationId: string;
  messageId: string;
  src: string;
  createdAt: number;
  senderName: string;
};

type ImageViewerProps = {
  images: ImageViewerItem[];
  selectedOperationId: string;
  onSelect: (operationId: string) => void;
  onClose: () => void;
};

function formatImageDate(timestamp: number) {
  const date = new Date(timestamp);
  const today = new Date();
  const yesterday = new Date();
  yesterday.setDate(today.getDate() - 1);
  const time = new Intl.DateTimeFormat("es", {
    hour: "numeric",
    minute: "2-digit",
  }).format(date);
  if (date.toDateString() === today.toDateString()) return `Hoy a la(s) ${time}`;
  if (date.toDateString() === yesterday.toDateString()) return `Ayer a la(s) ${time}`;
  const day = new Intl.DateTimeFormat("es", {
    day: "numeric",
    month: "long",
  }).format(date);
  return `${day} a la(s) ${time}`;
}

export function ImageViewer({
  images,
  selectedOperationId,
  onSelect,
  onClose,
}: ImageViewerProps) {
  const selectedIndex = images.findIndex(
    (image) => image.operationId === selectedOperationId,
  );
  const selectedImage = images[selectedIndex];
  const [zoomState, setZoomState] = useState({
    operationId: selectedOperationId,
    zoom: 1,
  });
  const zoom = zoomState.operationId === selectedOperationId ? zoomState.zoom : 1;
  const canNavigate = images.length > 1;
  const canGoPrevious = selectedIndex > 0;
  const canGoNext = selectedIndex >= 0 && selectedIndex < images.length - 1;

  const changeZoom = useCallback((update: (current: number) => number) => {
    setZoomState((current) => ({
      operationId: selectedOperationId,
      zoom: update(
        current.operationId === selectedOperationId ? current.zoom : 1,
      ),
    }));
  }, [selectedOperationId]);

  const moveSelection = useCallback((direction: -1 | 1) => {
    const nextIndex = selectedIndex + direction;
    if (nextIndex < 0 || nextIndex >= images.length) return;
    onSelect(images[nextIndex].operationId);
  }, [images, onSelect, selectedIndex]);

  useEffect(() => {
    const handleKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape") {
        onClose();
      } else if (event.key === "ArrowLeft") {
        moveSelection(-1);
      } else if (event.key === "ArrowRight") {
        moveSelection(1);
      } else if (event.key === "+" || event.key === "=") {
        changeZoom((current) => Math.min(3, current + 0.25));
      } else if (event.key === "-") {
        changeZoom((current) => Math.max(0.5, current - 0.25));
      }
    };
    window.addEventListener("keydown", handleKeyDown);
    return () => window.removeEventListener("keydown", handleKeyDown);
  }, [changeZoom, moveSelection, onClose]);

  const zoomLabel = `${Math.round(zoom * 100)}%`;

  if (!selectedImage) return null;

  return (
    <div
      aria-label="Visor de imagen"
      aria-modal="true"
      className="fixed inset-0 z-[100] flex flex-col bg-[#101010] text-white"
      onClick={onClose}
      role="dialog"
    >
      <header
        className="z-10 flex h-14 shrink-0 items-center justify-between bg-[#181818] px-4 shadow-md sm:px-6"
        onClick={(event) => event.stopPropagation()}
      >
        <div className="flex min-w-0 items-center gap-3">
          <span className="flex size-9 shrink-0 items-center justify-center rounded-full bg-[#39464d] text-xs font-semibold text-white">
            {selectedImage.senderName.slice(0, 1).toUpperCase()}
          </span>
          <div className="min-w-0">
            <p className="truncate text-sm font-medium">{selectedImage.senderName}</p>
            <p className="truncate text-xs text-[#b0b7bb]">
              {formatImageDate(selectedImage.createdAt)}
            </p>
          </div>
        </div>
        <div className="flex shrink-0 items-center gap-1">
          <span className="hidden px-2 text-xs text-[#b0b7bb] sm:inline">{zoomLabel}</span>
          <button
            aria-label="Alejar imagen"
            className="flex size-9 items-center justify-center rounded-full text-[#e2e5e7] transition hover:bg-white/10 disabled:opacity-40"
            disabled={zoom <= 0.5}
            onClick={(event) => {
              event.stopPropagation();
              changeZoom((current) => Math.max(0.5, current - 0.25));
            }}
            title="Alejar"
            type="button"
          >
            <ZoomOut aria-hidden="true" className="size-[18px]" />
          </button>
          <button
            aria-label="Acercar imagen"
            className="flex size-9 items-center justify-center rounded-full text-[#e2e5e7] transition hover:bg-white/10 disabled:opacity-40"
            disabled={zoom >= 3}
            onClick={(event) => {
              event.stopPropagation();
              changeZoom((current) => Math.min(3, current + 0.25));
            }}
            title="Acercar"
            type="button"
          >
            <ZoomIn aria-hidden="true" className="size-[18px]" />
          </button>
          <a
            aria-label="Descargar imagen"
            className="flex size-9 items-center justify-center rounded-full text-[#e2e5e7] transition hover:bg-white/10"
            download={`jchat-${selectedImage.messageId}.jpg`}
            href={selectedImage.src}
            onClick={(event) => event.stopPropagation()}
            title="Descargar"
          >
            <Download aria-hidden="true" className="size-[18px]" />
          </a>
          <button
            aria-label="Cerrar visor de imagen"
            autoFocus
            className="flex size-9 items-center justify-center rounded-full text-[#e2e5e7] transition hover:bg-white/10"
            onClick={(event) => {
              event.stopPropagation();
              onClose();
            }}
            title="Cerrar"
            type="button"
          >
            <X aria-hidden="true" className="size-5" />
          </button>
        </div>
      </header>

      <main
        className="relative flex min-h-0 flex-1 items-center justify-center overflow-auto px-12 py-3 sm:px-20"
      >
        {canNavigate && (
          <>
            <button
              aria-label="Imagen anterior"
              className="absolute left-3 top-1/2 z-10 flex size-10 -translate-y-1/2 items-center justify-center rounded-full bg-black/45 text-white transition hover:bg-black/75 disabled:cursor-not-allowed disabled:opacity-30 sm:left-6"
              disabled={!canGoPrevious}
              onClick={(event) => {
                event.stopPropagation();
                moveSelection(-1);
              }}
              type="button"
            >
              <ArrowLeft aria-hidden="true" className="size-5" />
            </button>
            <button
              aria-label="Imagen siguiente"
              className="absolute right-3 top-1/2 z-10 flex size-10 -translate-y-1/2 items-center justify-center rounded-full bg-black/45 text-white transition hover:bg-black/75 disabled:cursor-not-allowed disabled:opacity-30 sm:right-6"
              disabled={!canGoNext}
              onClick={(event) => {
                event.stopPropagation();
                moveSelection(1);
              }}
              type="button"
            >
              <ArrowRight aria-hidden="true" className="size-5" />
            </button>
          </>
        )}
        <Image
          alt={`Imagen de ${selectedImage.senderName}`}
          className="h-auto max-h-full max-w-full object-contain transition-transform duration-150"
          height={1200}
          src={selectedImage.src}
          style={{ transform: `scale(${zoom})` }}
          onClick={(event) => event.stopPropagation()}
          unoptimized
          width={1600}
        />
      </main>

      <nav
        aria-label="Imágenes de la conversación"
        className="flex h-[78px] w-full shrink-0 items-center overflow-x-auto border-t border-white/10 bg-[#181818] px-3"
        onClick={(event) => event.stopPropagation()}
      >
        <div className="mx-auto flex w-max min-w-max items-center gap-2 py-1">
          {images.map((image, index) => (
            <button
              aria-current={image.operationId === selectedOperationId ? "true" : undefined}
              aria-label={`Ver imagen ${index + 1} de ${images.length}, enviada por ${image.senderName}`}
              className={`group relative size-14 shrink-0 overflow-visible rounded border-2 transition sm:size-16 ${
                image.operationId === selectedOperationId
                  ? "border-[#00a884] opacity-100 ring-2 ring-[#00a884]/35"
                  : "border-transparent opacity-70 hover:border-[#00a884] hover:opacity-100 hover:ring-2 hover:ring-[#00a884]/35 focus-visible:border-[#00a884] focus-visible:opacity-100 focus-visible:ring-2 focus-visible:ring-[#00a884]/35"
              }`}
              key={image.operationId}
              onClick={() => onSelect(image.operationId)}
              title={image.senderName}
              type="button"
            >
              <Image
                alt=""
                className="h-full w-full rounded-sm object-cover"
                height={64}
                src={image.src}
                unoptimized
                width={64}
              />
              <span className="pointer-events-none absolute inset-x-0 bottom-0 truncate rounded-b-sm bg-black/80 px-1 py-0.5 text-[9px] font-medium text-white opacity-0 transition group-hover:opacity-100 group-focus-visible:opacity-100">
                {image.senderName}
              </span>
            </button>
          ))}
        </div>
      </nav>
    </div>
  );
}
