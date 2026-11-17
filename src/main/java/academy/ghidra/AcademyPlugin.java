package academy.ghidra;

import docking.ActionContext;
import docking.action.DockingAction;
import docking.action.MenuData;
import ghidra.MiscellaneousPluginPackage;
import ghidra.app.plugin.PluginCategoryNames;
import ghidra.app.plugin.ProgramPlugin;
import ghidra.app.services.GoToService;
import ghidra.framework.Application;
import ghidra.framework.plugintool.PluginInfo;
import ghidra.framework.plugintool.PluginTool;
import ghidra.framework.plugintool.util.PluginStatus;
import ghidra.program.model.address.Address;
import ghidra.program.model.listing.Program;
import ghidra.util.Msg;
import ghidra.util.Swing;

/**
 * Low Level Academy in the CodeBrowser: connects to the academy when the tool
 * opens, tells it which course binary is open, and answers its requests (see
 * {@link Commands}). The Academy menu reconnects, disconnects and shows the
 * connection's state.
 */
//@formatter:off
@PluginInfo(
	status = PluginStatus.RELEASED,
	packageName = MiscellaneousPluginPackage.NAME,
	category = PluginCategoryNames.COMMON,
	shortDescription = "Connects Ghidra to Low Level Academy",
	description = "Lets Low Level Academy lessons open addresses in this Ghidra and check your analysis "
		+ "of course binaries. Only programs the academy published are ever reported on. Sign in by "
		+ "running `academy login` in a terminal.",
	servicesRequired = { GoToService.class }
)
//@formatter:on
public class AcademyPlugin extends ProgramPlugin {

	private static final String MENU = "&Academy";

	private final AcademyClient client;

	public AcademyPlugin(PluginTool tool) {
		super(tool);
		client = new AcademyClient(new Host(), this::stateChanged, Application.getApplicationVersion());
	}

	@Override
	protected void init() {
		super.init();
		addAction("Connect", "Connect to Low Level Academy", c -> client.start());
		addAction("Disconnect", "Disconnect from Low Level Academy", c -> client.stop());
		addAction("Status", "Show the Low Level Academy connection", c -> showStatus());
		client.start();
	}

	@Override
	protected void dispose() {
		client.close();
		super.dispose();
	}

	@Override
	protected void programActivated(Program program) {
		client.programChanged();
	}

	@Override
	protected void programDeactivated(Program program) {
		client.programChanged();
	}

	private void addAction(String name, String description, java.util.function.Consumer<ActionContext> run) {
		DockingAction action = new DockingAction("Academy " + name, getName()) {
			@Override
			public void actionPerformed(ActionContext context) {
				run.accept(context);
			}
		};
		action.setMenuBarData(new MenuData(new String[] { MENU, name }));
		action.setDescription(description);
		tool.addAction(action);
	}

	private void stateChanged(AcademyClient.State state, String detail) {
		Swing.runLater(() -> tool.setStatusInfo("Academy: " + detail));
	}

	private void showStatus() {
		Program program = currentProgram;
		String open = program == null ? "No program open."
				: client.state() == AcademyClient.State.CONNECTED
						? program.getName() + (client.isCourseBinary(program) ? " is a course binary: lessons can see it."
								: " isn't a course binary: nothing about it is shared.")
						: program.getName();
		Msg.showInfo(this, null, "Low Level Academy",
			"State: " + client.state() + "\n" + client.detail() + "\n\n" + open);
	}

	/** The CodeBrowser as the client sees it. */
	private final class Host implements ProgramHost {
		@Override
		public Program currentProgram() {
			return currentProgram;
		}

		@Override
		public boolean goTo(Address address) {
			GoToService goTo = tool.getService(GoToService.class);
			if (goTo == null) {
				return false;
			}
			boolean[] moved = { false };
			Swing.runNow(() -> moved[0] = goTo.goTo(address));
			return moved[0];
		}
	}
}
