const paths = {
  monitor: "M4 4h16a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2ZM12 18v3m-4 0h8",
  phone: "M8 2h8a2 2 0 0 1 2 2v16a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2Zm3 17h2",
  settings: "M9 4l.6-2h4.8l.6 2 2.4 1.4 2-.5 2.4 4.2-1.4 1.5v2.8l1.4 1.5-2.4 4.2-2-.5L15 20l-.6 2H9.6L9 20l-2.4-1.4-2 .5-2.4-4.2 1.4-1.5v-2.8L2.2 9.1l2.4-4.2 2 .5L9 4ZM15.5 12a3.5 3.5 0 1 1-7 0 3.5 3.5 0 1 1 7 0Z",
  shield: "M12 2c3 2 5.5 3 9 3v6c0 5-3 8.5-9 11-6-2.5-9-6-9-11V5c3.5 0 6-1 9-3ZM8.5 12l2.5 2.5 5-5",
  refresh: "M20.5 10A8.6 8.6 0 0 0 5 7l-2 3m0-6v6h6m-5.5 4A8.6 8.6 0 0 0 19 17l2-3m0 6v-6h-6",
  arrow: "M4 12h16m-7-7 7 7-7 7",
  close: "M6 6l12 12M6 18 18 6",
  edit: "m15 5 4 4M4 20l4.5-1L21 6.5a1.4 1.4 0 0 0 0-2l-1.5-1.5a1.4 1.4 0 0 0-2 0L5 15.5 4 20Z",
  chevron: "m9 6 6 6-6 6",
  check: "m5 12 4 4L19 6",
  info: "M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0Zm-10 4v-5m0-3v.1",
};

export function Icon({ name, size = 20 }: { name: keyof typeof paths; size?: number }) {
  return (
    <svg aria-hidden="true" width={size} height={size} viewBox="0 0 24 24" fill="none"
      stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
      <path d={paths[name]} />
    </svg>
  );
}
