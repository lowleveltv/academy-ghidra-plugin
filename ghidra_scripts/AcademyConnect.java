// Connects this headless Ghidra to Low Level Academy and answers its requests
// about the script's program for ACADEMY_HEADLESS_SECONDS (default 60), then
// disconnects. Used by scripts/e2e.sh; learners use the CodeBrowser plugin.
//
//   analyzeHeadless <project dir> <name> -import vault -postScript AcademyConnect.java
//
//@category Academy
import academy.ghidra.AcademyClient;
import academy.ghidra.ProgramHost;
import ghidra.app.script.GhidraScript;
import ghidra.framework.Application;
import ghidra.program.model.address.Address;
import ghidra.program.model.listing.Program;

public class AcademyConnect extends GhidraScript {

	@Override
	protected void run() throws Exception {
		Program program = currentProgram;
		long seconds = Long.parseLong(System.getenv().getOrDefault("ACADEMY_HEADLESS_SECONDS", "60"));
		AcademyClient client = new AcademyClient(new ProgramHost() {
			@Override
			public Program currentProgram() {
				return program;
			}

			@Override
			public boolean goTo(Address address) {
				return false;
			}
		}, (state, detail) -> println("academy: " + state + ": " + detail), Application.getApplicationVersion());
		client.start();
		long end = System.currentTimeMillis() + seconds * 1000;
		while (System.currentTimeMillis() < end && !monitor.isCancelled()) {
			if (client.state() == AcademyClient.State.SIGNED_OUT) {
				break;
			}
			Thread.sleep(250);
		}
		client.close();
	}
}
