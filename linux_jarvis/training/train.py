import argparse
from datasets import load_dataset
from transformers import AutoModelForCausalLM,AutoTokenizer
from trl import SFTConfig,SFTTrainer,DPOConfig,DPOTrainer

def main():
    p=argparse.ArgumentParser(); p.add_argument("stage",choices=["sft","dpo"])
    p.add_argument("--model",required=True); p.add_argument("--data",required=True); p.add_argument("--out",required=True)
    p.add_argument("--epochs",type=float,default=1.0); p.add_argument("--max-length",type=int,default=1024)
    p.add_argument("--batch-size",type=int,default=1); p.add_argument("--grad-accum",type=int,default=16)
    a=p.parse_args(); ds=load_dataset("json",data_files=a.data,split="train")
    tok=AutoTokenizer.from_pretrained(a.model,use_fast=True)
    if tok.pad_token is None: tok.pad_token=tok.eos_token
    model=AutoModelForCausalLM.from_pretrained(a.model,torch_dtype="auto",low_cpu_mem_usage=True)
    model.config.use_cache=False
    lr=(1e-5 if "Qwen3" in a.model else 8e-6) if a.stage=="sft" else 5e-7
    common=dict(output_dir=a.out,num_train_epochs=a.epochs,per_device_train_batch_size=a.batch_size,
      gradient_accumulation_steps=a.grad_accum,learning_rate=lr,lr_scheduler_type="cosine",
      warmup_ratio=0.04 if a.stage=="sft" else 0.03,logging_steps=10,save_steps=250,
      save_total_limit=3,gradient_checkpointing=True,bf16=True,fp16=False,optim="adamw_torch",
      report_to="none",seed=42,dataloader_num_workers=2)
    if a.stage=="sft":
        args=SFTConfig(**common,max_length=a.max_length,packing=True,assistant_only_loss=True)
        trainer=SFTTrainer(model=model,args=args,train_dataset=ds,processing_class=tok)
    else:
        args=DPOConfig(**common,beta=0.1,max_length=a.max_length,max_prompt_length=min(512,a.max_length//2),
                       precompute_ref_log_probs=True)
        trainer=DPOTrainer(model=model,args=args,train_dataset=ds,processing_class=tok)
    trainer.train(); trainer.save_model(a.out); tok.save_pretrained(a.out)

if __name__=="__main__": main()
