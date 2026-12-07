package opensuite.race;

import opensuite.core.HttpClient;
import opensuite.core.HttpMessage;
import opensuite.core.HttpService;

/** One request of a run: what to call it, where it goes, what is sent and with which options (a template, copied per send). */
public record RaceRequest(String label, HttpService service, HttpMessage request, HttpClient.Options options) { }
