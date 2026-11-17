package academy.ghidra;

import ghidra.program.model.address.Address;
import ghidra.program.model.listing.Program;

/**
 * Where the client finds the program to answer about: the CodeBrowser's
 * current program in the GUI plugin, or the script's program in headless
 * mode.
 */
public interface ProgramHost {

	/** The program the learner is looking at, or null. */
	Program currentProgram();

	/** Moves the learner's cursor to address; false if there's no UI to move. */
	boolean goTo(Address address);
}
