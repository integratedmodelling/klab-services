import "reflect-metadata";
import { Container, ContainerModule, decorate, injectable } from "inversify";
import { configureModelElement, configureViewerOptions, loadDefaultModules, LocalModelSource,
  TYPES, SGraphImpl, SGraphView, SNodeImpl, SPortImpl, SLabelImpl, SLabelView, SEdgeImpl,
  RectangularNodeView, MouseListener, SelectMouseListener, InitializeCanvasBoundsAction, moveFeature, selectFeature, edgeLayoutFeature, svg,
  type IView, type RenderingContext, type SModelElementImpl, type IActionDispatcher } from "sprotty";
import { BringToFrontAction, FitToScreenAction, SelectAction, SelectAllAction, type Point, type Selectable } from "sprotty-protocol";

class DiagramSelectMouseListener extends SelectMouseListener {
  protected override handleSelectTarget(target: SModelElementImpl & Selectable,
    deselected: SModelElementImpl[], event: MouseEvent) {
    // ELK containers and their contents are flattened into SVG siblings in paint order.
    // Raising a selected container would cover its contents and intercept their clicks.
    return super.handleSelectTarget(target, deselected, event)
      .filter(action => !("kind" in action) || action.kind !== BringToFrontAction.KIND);
  }
}

decorate(injectable(), DiagramSelectMouseListener);

class ElkEdge extends SEdgeImpl { sections: { points: Point[]; arrow: boolean }[] = []; }
/** Render ELK's exact routes, including multi-section edges, without Sprotty re-routing them. */
class ElkEdgeView implements IView {
  render(edge: Readonly<ElkEdge>, context: RenderingContext) {
    return svg("g", { "class-sprotty-edge": true, "class-selected": edge.selected },
      ...edge.sections.flatMap(section => {
        const p = section.points;
        if (p.length < 2) return [];
        const paths = [svg("path", { d: p.map((point, i) => `${i ? "L" : "M"}${point.x},${point.y}`).join(" "),
          fill: "none" })];
        if (section.arrow) {
          const end = p[p.length - 1], previous = p[p.length - 2];
          const angle = Math.atan2(end.y - previous.y, end.x - previous.x);
          paths.push(svg("path", { "class-arrow": true, d: `M${end.x},${end.y} L${end.x - 9 * Math.cos(angle - .45)},${end.y - 9 * Math.sin(angle - .45)} L${end.x - 9 * Math.cos(angle + .45)},${end.y - 9 * Math.sin(angle + .45)} Z` }));
        }
        return paths;
      }), ...context.renderChildren(edge));
  }
}
decorate(injectable(), ElkEdgeView);

class Inspector extends MouseListener {
  constructor(private readonly inspect: (id: string) => void,
    private readonly hover?: (id: string | undefined, event: MouseEvent) => void,
    private readonly activate?: (id: string) => void) { super(); }
  mouseDown(target: SModelElementImpl) {
    let element = target;
    while (element.type === "label" && "parent" in element) element = element.parent as SModelElementImpl;
    this.inspect(element.id);
    return [];
  }
  mouseMove(target: SModelElementImpl, event: MouseEvent) {
    let element = target;
    while (element.type === "label" && "parent" in element) element = element.parent as SModelElementImpl;
    this.hover?.(event.buttons ? undefined : element.id, event); return [];
  }
  mouseOut(_target: SModelElementImpl, event: MouseEvent) { this.hover?.(undefined, event); return []; }
  doubleClick(target: SModelElementImpl) {
    let element = target;
    while (element.type === "label" && "parent" in element) element = element.parent as SModelElementImpl;
    this.activate?.(element.id); return [];
  }
}

export function createViewer(baseDiv: string, inspect: (id: string) => void,
  hover?: (id: string | undefined, event: MouseEvent) => void, activate?: (id: string) => void) {
  const container = new Container();
  loadDefaultModules(container);
  container.load(new ContainerModule((bind, unbind, isBound, rebind) => {
    const context = { bind, unbind, isBound, rebind };
    rebind(SelectMouseListener).to(DiagramSelectMouseListener).inSingletonScope();
    bind(TYPES.ModelSource).to(LocalModelSource).inSingletonScope();
    bind(TYPES.MouseListener).toConstantValue(new Inspector(inspect, hover, activate));
    configureModelElement(context, "graph", SGraphImpl, SGraphView);
    configureModelElement(context, "node", SNodeImpl, RectangularNodeView, { disable: [moveFeature] });
    configureModelElement(context, "port", SPortImpl, RectangularNodeView, { enable: [selectFeature] });
    configureModelElement(context, "label", SLabelImpl, SLabelView, { disable: [edgeLayoutFeature] });
    configureModelElement(context, "edge", ElkEdge, ElkEdgeView);
    configureViewerOptions(context, { baseDiv, hiddenDiv: `${baseDiv}-hidden`, popupDiv: `${baseDiv}-popup`,
      needsClientLayout: false, needsServerLayout: false, zoomLimits: { min: .05, max: 4 } });
  }));
  const source = container.get<LocalModelSource>(TYPES.ModelSource);
  const dispatcher = container.get<IActionDispatcher>(TYPES.IActionDispatcher);
  const fit = async (elementIds: string[] = []) => {
    // Sprotty tracks window resize, but inspector/sidebar changes resize only this canvas.
    const canvas = document.getElementById(baseDiv);
    if (canvas) {
      const bounds = canvas.getBoundingClientRect();
      // Dialog entrance transforms change the visual rectangle without resizing the canvas.
      await dispatcher.dispatch(InitializeCanvasBoundsAction.create({ x: bounds.left + window.scrollX,
        y: bounds.top + window.scrollY, width: canvas.clientWidth, height: canvas.clientHeight }));
    }
    await dispatcher.dispatch(FitToScreenAction.create(elementIds, { padding: 24, maxZoom: 1 }));
  };
  return { source, fit, focus: async (id: string) => {
    await dispatcher.dispatch(SelectAllAction.create({ select: false }));
    await dispatcher.dispatch(SelectAction.create({ selectedElementsIDs: [id] }));
    await fit([id]);
  },
    dispose: () => container.unbindAll() };
}
