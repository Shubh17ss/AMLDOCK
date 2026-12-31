package nz.amldock.eiv;

/** The EIV service could not be reached or gave an answer we can't use. Always worth trying again. */
public class EivException extends RuntimeException {

    public EivException(String message, Throwable cause) {
        super(message, cause);
    }
}
