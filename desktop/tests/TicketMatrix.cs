using System;
using System.Text;

namespace EchoGuardDesktop
{
    // Same strict main path as SpeechEventTracker. Do not invoke an ASR engine.
    internal static class TicketMatrix
    {
        public static void Main()
        {
            using (var input = new System.IO.StreamReader(Console.OpenStandardInput(), Encoding.UTF8))
            using (var output = new System.IO.StreamWriter(Console.OpenStandardOutput(), new UTF8Encoding(false))) {
                string line;
                while ((line = input.ReadLine()) != null) {
                    string[] fields = line.Split('\t');
                    var task = new WatchTask { Id = fields[1], Keyword = fields[1], Category = TaskCategory.QUEUE_NUMBER };
                    var result = QueueNumberMatcher.LiveQueue(QueueNumberMatcher.MatchNumber(fields[0], task));
                    if (result == null) output.WriteLine("MISS");
                    else if (result.Level == MatchLevel.HIGH_CONFIDENCE) output.WriteLine("AUTO");
                    else if (result.Level == MatchLevel.FUZZY_SUSPECT) output.WriteLine("REVIEW");
                    else throw new InvalidOperationException("Unexpected level");
                }
            }
        }
    }
}
