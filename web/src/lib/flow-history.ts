import { EdgeChangeset, NodeChangeset, type EdgeChange, type NodeChange } from "@xyflow/react";
import {
  EDGE_MARKER,
  EDGE_STYLE,
  type FlowNodeData,
  type StudioEdge,
  type StudioNode,
} from "@/lib/flow-layout";

/**
 * Undoable flow editor document: nodes, edges and the flow-level dataSource JSON text.
 * MCP publication settings are saved separately and intentionally excluded from this history.
 */
export type FlowDocument = {
  nodes: StudioNode[];
  edges: StudioEdge[];
  dataSourceText: string;
};

export type FlowHistoryEntry = {
  doc: FlowDocument;
  key: string;
  label: string;
  time: number;
  coalesceKey?: string;
};

export type FlowHistoryState = {
  doc: FlowDocument;
  currentKey: string;
  entries: FlowHistoryEntry[];
  index: number;
  savedKey: string;
  lastCommitAt: number;
};

export type FlowHistoryAction =
  | { type: "commit"; doc: FlowDocument; label: string; coalesceKey?: string; now?: number }
  | { type: "commitCurrent"; label: string; now?: number }
  | { type: "nodeChanges"; changes: NodeChange<StudioNode>[]; now?: number }
  | { type: "edgeChanges"; changes: EdgeChange<StudioEdge>[]; now?: number }
  | { type: "undo" }
  | { type: "redo" }
  | { type: "markSaved"; key?: string };

const MAX_HISTORY = 100;
const COALESCE_MS = 1200;

function cloneJson<T>(value: T): T {
  return JSON.parse(JSON.stringify(value)) as T;
}

export function cloneDocumentNode(node: StudioNode): StudioNode {
  const data = node.data;
  const clean: FlowNodeData = {
    category: data.category,
    kind: data.kind,
    ...(data.kindLabel ? { kindLabel: data.kindLabel } : {}),
    ...(data.icon ? { icon: data.icon } : {}),
    label: data.label,
    ...(data.description !== undefined ? { description: data.description } : {}),
    config: cloneJson(data.config ?? {}),
    ...(data.end ? { end: true } : {}),
  };
  return {
    id: node.id,
    type: "flowNode",
    position: {
      x: Math.round(node.position.x * 100) / 100,
      y: Math.round(node.position.y * 100) / 100,
    },
    data: clean,
  };
}

export function cloneDocumentEdge(edge: StudioEdge): StudioEdge {
  // sourceHandle/targetHandle are derived by canvasGraph and selected is view-only; neither is persisted in DSL.
  const {
    selected: _selected,
    sourceHandle: _sourceHandle,
    targetHandle: _targetHandle,
    ...rest
  } = edge;
  const copy = cloneJson(rest) as StudioEdge;
  if (!copy.type) copy.type = "smoothstep";
  if (!copy.markerEnd) copy.markerEnd = EDGE_MARKER;
  if (!copy.style) copy.style = EDGE_STYLE;
  return copy;
}

export function prepareDocument(doc: FlowDocument): FlowDocument {
  return {
    nodes: doc.nodes.map(cloneDocumentNode),
    edges: doc.edges.map(cloneDocumentEdge),
    dataSourceText: doc.dataSourceText,
  };
}

export function documentKey(doc: FlowDocument): string {
  return JSON.stringify(prepareDocument(doc));
}

function entryFrom(doc: FlowDocument, label: string, time: number, coalesceKey?: string): FlowHistoryEntry {
  const prepared = prepareDocument(doc);
  return {
    doc: prepared,
    key: JSON.stringify(prepared),
    label,
    time,
    ...(coalesceKey ? { coalesceKey } : {}),
  };
}

function trimEntries(entries: FlowHistoryEntry[], index: number): { entries: FlowHistoryEntry[]; index: number } {
  if (entries.length <= MAX_HISTORY) return { entries, index };
  const drop = entries.length - MAX_HISTORY;
  return { entries: entries.slice(drop), index: Math.max(0, index - drop) };
}

export function createFlowHistory(initial: FlowDocument): FlowHistoryState {
  const prepared = prepareDocument(initial);
  const key = JSON.stringify(prepared);
  return {
    doc: prepared,
    currentKey: key,
    entries: [{ doc: prepared, key, label: "初始状态", time: 0 }],
    index: 0,
    savedKey: key,
    lastCommitAt: 0,
  };
}

function commitCurrentDocument(
  state: FlowHistoryState,
  nextDoc: FlowDocument,
  label: string,
  now: number,
  coalesceKey?: string,
): FlowHistoryState {
  const entry = entryFrom(nextDoc, label, now, coalesceKey);
  const top = state.entries[state.index];
  if (entry.key === top.key) {
    return { ...state, doc: nextDoc, currentKey: entry.key };
  }
  let entries = state.entries.slice(0, state.index + 1);
  entries.push(entry);
  const trimmed = trimEntries(entries, entries.length - 1);
  return {
    ...state,
    doc: nextDoc,
    currentKey: entry.key,
    entries: trimmed.entries,
    index: trimmed.index,
    lastCommitAt: now,
  };
}

function commitDocument(
  state: FlowHistoryState,
  nextDoc: FlowDocument,
  label: string,
  coalesceKey: string | undefined,
  now: number,
): FlowHistoryState {
  const entry = entryFrom(nextDoc, label, now, coalesceKey);
  const top = state.entries[state.index];
  if (entry.key === top.key) {
    return { ...state, doc: nextDoc, currentKey: entry.key };
  }
  if (
    coalesceKey
    && state.lastCommitAt > 0
    && now - state.lastCommitAt <= COALESCE_MS
    && state.currentKey === top.key
    && top.coalesceKey === coalesceKey
    && top.label === label
  ) {
    const entries = [...state.entries];
    entries[state.index] = entry;
    return { ...state, doc: nextDoc, currentKey: entry.key, entries, lastCommitAt: now };
  }
  if (state.currentKey !== top.key) {
    // Preserve an uncommitted change (for example a drag position) before a new edit.
    let entries = state.entries.slice(0, state.index + 1);
    entries.push(entryFrom(state.doc, "调整画布", state.lastCommitAt || now));
    entries.push(entry);
    const trimmed = trimEntries(entries, entries.length - 1);
    return {
      ...state,
      doc: nextDoc,
      currentKey: entry.key,
      entries: trimmed.entries,
      index: trimmed.index,
      lastCommitAt: now,
    };
  }
  let entries = state.entries.slice(0, state.index + 1);
  entries.push(entry);
  const trimmed = trimEntries(entries, entries.length - 1);
  return {
    ...state,
    doc: nextDoc,
    currentKey: entry.key,
    entries: trimmed.entries,
    index: trimmed.index,
    lastCommitAt: now,
  };
}

function updateCurrent(state: FlowHistoryState, nextDoc: FlowDocument, key?: string): FlowHistoryState {
  return {
    ...state,
    doc: nextDoc,
    currentKey: key ?? documentKey(nextDoc),
  };
}

export function flowHistoryReducer(state: FlowHistoryState, action: FlowHistoryAction): FlowHistoryState {
  switch (action.type) {
    case "commit": {
      return commitDocument(state, action.doc, action.label, action.coalesceKey, action.now ?? Date.now());
    }
    case "commitCurrent": {
      return commitCurrentDocument(state, state.doc, action.label, action.now ?? Date.now());
    }
    case "nodeChanges": {
      const known = new Set(state.doc.nodes.map((node) => node.id));
      const filtered = action.changes.filter((change) => known.has(change.id));
      if (!filtered.length) return state;
      const nextNodes = new NodeChangeset<StudioNode>(filtered).applyTo(state.doc.nodes);
      const nextDoc = { ...state.doc, nodes: nextNodes };
      const now = action.now ?? Date.now();
      if (filtered.some((change) => change.type === "remove")) {
        return commitDocument(state, nextDoc, "删除节点", undefined, now);
      }
      const affectsDocument = filtered.some((change) =>
        change.type === "position" || change.type === "add" || change.type === "replace"
        || change.type === "update" || change.type === "data",
      );
      if (!affectsDocument) return { ...state, doc: nextDoc };
      const finalDrag = filtered.some((change) => change.type === "position" && change.dragging === false);
      if (finalDrag) {
        return commitCurrentDocument(state, nextDoc, "移动节点", now);
      }
      return updateCurrent(state, nextDoc);
    }
    case "edgeChanges": {
      const known = new Set(state.doc.edges.map((edge) => edge.id));
      const filtered = action.changes.filter((change) => known.has(change.id));
      if (!filtered.length) return state;
      const nextEdges = new EdgeChangeset<StudioEdge>(filtered).applyTo(state.doc.edges);
      const nextDoc = { ...state.doc, edges: nextEdges };
      if (filtered.some((change) => change.type === "remove")) {
        return commitDocument(state, nextDoc, "删除连线", undefined, action.now ?? Date.now());
      }
      return { ...state, doc: nextDoc };
    }
    case "undo": {
      if (state.index <= 0) return state;
      const index = state.index - 1;
      const target = state.entries[index];
      return {
        ...state,
        doc: prepareDocument(target.doc),
        currentKey: target.key,
        index,
        lastCommitAt: 0,
      };
    }
    case "redo": {
      if (state.index >= state.entries.length - 1) return state;
      const index = state.index + 1;
      const target = state.entries[index];
      return {
        ...state,
        doc: prepareDocument(target.doc),
        currentKey: target.key,
        index,
        lastCommitAt: 0,
      };
    }
    case "markSaved": {
      return { ...state, savedKey: action.key ?? state.currentKey };
    }
    default:
      return state;
  }
}
